"""Build and test both ARM64 candidates serially on the administrative Linux runner."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time

import aqk8_jvm as jvm
from aqk9_oci import BASES, MANDREL, USERS, Layout, check, labels
from aqk9_oci_e2e import JDK, MONGO, Lab

APP = Path("build/e2e-app")
SOURCE = Path("build/oci-source")
INPUT = SOURCE / "build/native-sources"
DOCKER = ["docker", "--host", "unix:///var/run/docker.sock"]
PRIVATE = Path("/dev/shm/aqk-oci")


def run(*args, timeout=300, **kwargs):
    return subprocess.run(args, check=True, timeout=timeout, stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, **kwargs).stdout.strip()


def prepare():
    # Only tracked files at the clean producer revision enter the separate Gradle workspace.
    check(not SOURCE.exists() and not SOURCE.is_symlink())
    SOURCE.mkdir()
    run("git", "-c", f"safe.directory={Path.cwd()}", "checkout-index", "--all", "--prefix=" + str(SOURCE) + "/")


def preflight(workspace, private, uid, gid):
    # The daemon resolves bind sources in its own mount namespace. Check both
    # paths before spending time on native-image or generating lab keys.
    check(run("findmnt", "-n", "-o", "FSTYPE", "-T", private) == b"tmpfs")
    run(*DOCKER, "buildx", "version")
    run(*DOCKER, "image", "inspect", "-f", "{{.Id}}", JDK, MONGO)
    check(run(*DOCKER, "image", "inspect", "--platform=linux/arm64",
              "-f", "{{.Os}}/{{.Architecture}}", MANDREL) == b"linux/arm64")
    with tempfile.TemporaryDirectory(dir=workspace) as first, tempfile.TemporaryDirectory(dir=private) as second:
        nonce = secrets.token_hex(16).encode("ascii")
        (Path(first) / "probe").write_bytes(nonce)
        with owned_container("--read-only", "--user", f"{uid}:{gid}",
                             "--mount", f"type=bind,src={Path(first).resolve()},dst=/input,readonly",
                             "--mount", f"type=bind,src={Path(second).resolve()},dst=/output",
                             "--entrypoint", "/bin/bash", MANDREL, "-ec",
                             "cat /input/probe > /output/probe") as cid:
            run(*DOCKER, "start", "-a", cid)
        check((Path(second) / "probe").read_bytes() == nonce)
    print("AQK9_WORKER_PREFLIGHT=PASS", flush=True)


@contextmanager
def owned_container(*args):
    # A killed CLI does not imply that its daemon-side container stopped.
    label = "aqk9.build=" + secrets.token_hex(16)
    query = [*DOCKER, "ps", "-aq", "--no-trunc", "--filter", "label=" + label]
    cid = None
    check(not run(*query))
    try:
        cid = run(*DOCKER, "create", "--pull=never", "--network=none", "--log-driver=none",
                  "--cap-drop=ALL", "--security-opt=no-new-privileges",
                  "--label", label, "--platform=linux/arm64", *args).decode()
        check(re.fullmatch("[a-f0-9]{64}", cid) and run(*query).decode() == cid)
        yield cid
    finally:
        remaining = run(*query).decode()
        if remaining:
            check(re.fullmatch("[a-f0-9]{64}", remaining) and (cid is None or cid == remaining))
            run(*DOCKER, "rm", "-fv", remaining, timeout=15)
        check(not run(*query))


def compile_native():
    check((INPUT / "native-builder.image").read_text().strip() == MANDREL)
    check(not list(INPUT.glob("*-runner")))
    start = time.monotonic()
    with owned_container("--cpus=4", "--memory=6g", "--memory-swap=7g",
                         "--user", f"{os.getuid()}:{os.getgid()}", "-e", "HOME=/tmp",
                         "--mount", f"type=bind,src={INPUT.resolve()},dst=/work", "-w", "/work",
                         "--entrypoint", "/bin/bash", MANDREL, "-ec",
                         "exec native-image $(cat native-image.args) -J-Xmx4g --parallelism=2") as cid:
        log = run(*DOCKER, "start", "-a", cid, timeout=2700)
        check(run(*DOCKER, "inspect", "-f", "{{.State.ExitCode}}", cid) == b"0")
        peak = re.search(rb"Peak RSS:\s*([0-9.]+)\s*(MiB|GiB|MB|GB)\b", log)
        if peak:
            print("AQK9_COMPILER_PEAK_RSS=" + b"".join(peak.groups()).decode(), flush=True)
    print(f"AQK9_COMPILE_SECONDS={int(time.monotonic() - start)}", flush=True)
    binary, = INPUT.glob("*-runner")
    check(binary.is_file() and not binary.is_symlink())
    with binary.open("rb") as stream:
        header = stream.read(64)
    check(len(header) == 64 and header[:6] == b"\x7fELF\x02\x01" and header[18:20] == b"\xb7\x00")
    return binary


def verify_files(variant, image, expected):
    with owned_container(image) as cid:
        with tempfile.TemporaryDirectory() as temp:
            archive = Path(temp) / "root.tar"
            run(*DOCKER, "export", "-o", archive, cid)
            found = {}
            with tarfile.open(archive) as root:
                for member in root:
                    name = member.name.removeprefix("./")
                    leaf = name.rsplit("/", 1)[-1]
                    if variant == "native":
                        check(leaf not in ("java", "javac", "libjvm.so", "native-image", "gradle"))
                    if member.isdir():
                        continue
                    if name.startswith(("deployments/", "work/")):
                        check(member.isreg() and name not in found)
                        with root.extractfile(member) as stream:
                            found[name] = hashlib.file_digest(stream, "sha256").hexdigest()
            check(found == expected)


@contextmanager
def loaded_image(local, archive, layout):
    # Only untag the exact transient reference we loaded. Keep the Buildx cache.
    query = [*DOCKER, "image", "ls", "-q", "--no-trunc", "--filter", "reference=" + local]
    check(not run(*query))
    try:
        run(*DOCKER, "image", "load", "-i", archive)
        runtime = run(*DOCKER, "image", "inspect", "-f", "{{.Id}}", local).decode()
        check(runtime in (layout.image_id, layout.digest))
        yield runtime
    finally:
        if run(*query):
            check(run(*DOCKER, "image", "inspect", "-f", "{{.Id}}", local).decode()
                  in (layout.image_id, layout.digest))
            run(*DOCKER, "image", "rm", "--no-prune", local)
        check(not run(*query))


def build(variant, identity, source, hashes, binary, app_inventory):
    started = time.monotonic()
    native = variant == "native"
    payload = jvm.digest(binary) if native else app_inventory
    expected = ({"work/application": payload} if native else
                {key.replace("quarkus-app/", "deployments/", 1): value for key, value in hashes.items()})
    meta = labels(variant, identity["imageName"], identity["serviceName"], identity["projectVersion"],
                  source["commitSha"], source["pipelineNumber"], source["pipelineReruns"], payload)
    dockerfile = Path("src/main/docker/Dockerfile." + ("native-arm64" if native else "jvm"))
    bases = [line.split("@")[-1] for line in dockerfile.read_text().splitlines() if line.startswith("FROM ")]
    check(bases == [BASES[variant]])
    dest = Path("build/oci") / variant
    local = f"aqk-lab-{variant}:{source['pipelineNumber']}.{source['pipelineReruns']}.{secrets.token_hex(12)}"
    with tempfile.TemporaryDirectory() as tmp:
        context = Path(tmp) / "context"
        context.mkdir()
        if native:
            shutil.copyfile(binary, context / "application-runner")
        else:
            shutil.copytree(APP, context / "build/quarkus-app")
        args = [part for key, value in meta.items() for part in ("--label", f"{key}={value}")]
        run(*DOCKER, "buildx", "build", "--platform=linux/arm64", "--network=none",
            "--provenance=false", "--sbom=false", "--output", f"type=oci,tar=false,dest={dest}",
            "-t", local, "-f", dockerfile, *args, context, timeout=600)
        layout = Layout(variant)
        layout.verify()
        check(meta.items() <= layout.config["Labels"].items())
        # Exercise exactly the bytes retained for the publisher.
        archive = Path(tmp) / "image.tar"
        with tarfile.open(archive, "w") as output:
            for name in ("oci-layout", "index.json", "blobs"):
                output.add(dest / name, arcname=name)
        with loaded_image(local, archive, layout) as runtime:
            verify_files(variant, runtime, expected)
            Lab(variant, runtime, APP.resolve(), False, root=Path.cwd(), private=PRIVATE).execute()
            print(f"AQK9_PASS={variant}", flush=True)
    check(Layout(variant).digest == layout.digest)
    layout.verify()
    print(f"AQK9_VARIANT_SECONDS={variant}:{int(time.monotonic() - started)}", flush=True)
    print(f"AQK9_OCI=PASS VARIANT={variant} MANIFEST={layout.digest} CONFIG={layout.image_id} "
          f"PAYLOAD={payload}", flush=True)


def execute(source, expected_inventory):
    started = time.monotonic()
    identity = json.loads(Path("template/identity.json").read_bytes())
    check(re.fullmatch(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", identity["imageName"]))
    hashes = jvm.inventory(APP, identity)
    inventory = jvm.inventory_digest(hashes)
    check(inventory == expected_inventory)
    Path("build/oci").mkdir()
    preflight(INPUT, PRIVATE, os.getuid(), os.getgid())
    binary = compile_native()
    for variant in USERS:
        build(variant, identity, source, hashes, binary, inventory)
    check(jvm.inventory(APP, identity) == hashes)
    print(f"AQK9_OCI_SECONDS={int(time.monotonic() - started)}", flush=True)


if __name__ == "__main__":
    try:
        # The checkout can prepare sources on release tags. Docker operations belong to the installed entrypoint.
        check(sys.argv[1:] == ["prepare"] and jvm.provenance()["event"] == "tag")
        prepare()
    except Exception as exc:
        sys.exit(f"AQK9_OCI=FAIL ({type(exc).__name__})")
