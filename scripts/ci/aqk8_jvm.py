"""Build a verified JVM candidate from a clean Quarkus fast-jar output (Python 3.11+)."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
from zipfile import ZipFile

APP = Path("build/quarkus-app")
OUTPUT = Path("build/artifacts")
RUNNER = "quarkus-run.jar"
DEPENDENCIES = "quarkus-app-dependencies.txt"
GENERATED = "quarkus/generated-bytecode.jar"
TRANSFORMED = "quarkus/transformed-bytecode.jar"
INDEX = "quarkus/quarkus-application.dat"
VERSION_RE = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"


class InvalidCandidate(Exception):
    pass


def require(ok, reason):
    if not ok:
        raise InvalidCandidate(reason)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def provenance(local=False, expected_version=None):
    def git(*args):
        return subprocess.check_output(["git", "-c", f"safe.directory={Path.cwd()}", *args],
                                       text=True, stderr=subprocess.DEVNULL).strip()

    sha = git("rev-parse", "HEAD")
    dirty = bool(git("status", "--porcelain"))
    require(re.fullmatch("[0-9a-f]{40}", sha), "invalid Git revision")
    if local:
        return dict(commitSha=sha, event="local", pipelineNumber=None, pipelineReruns=None, dirty=dirty)
    event = os.getenv("CI_PIPELINE_EVENT")
    number = os.getenv("CI_PIPELINE_NUMBER", "")
    require(not dirty and sha == os.getenv("CI_COMMIT_SHA"), "checkout differs from CI commit")
    if event in ("push", "pull_request"):
        require(os.getenv("CI_COMMIT_BRANCH") == "main", "unexpected CI event or target")
    elif event == "tag":
        ref = os.getenv("CI_COMMIT_REF", "")
        require(re.fullmatch(r"refs/tags/v" + VERSION_RE, ref), "unexpected CI event or target")
        if expected_version is not None:
            require(ref == f"refs/tags/v{expected_version}", "tag and project version mismatch")
    else:
        require(False, "unexpected CI event or target")
    require(re.fullmatch("[1-9][0-9]{0,17}", number), "invalid pipeline number")
    reruns = os.getenv("CI_PIPELINE_RERUNS") or "0"
    require(re.fullmatch("0|[1-9][0-9]{0,8}", reruns), "invalid pipeline retry count")
    return dict(commitSha=sha, event=event, pipelineNumber=int(number), pipelineReruns=int(reruns), dirty=False)


def jar_manifest(jar, identity):
    text = jar.read("META-INF/MANIFEST.MF").decode().replace("\r\n", "\n").replace("\n ", "")
    fields = {}
    for line in text.splitlines():
        if not line:
            break
        key, value = line.split(": ", 1)
        require(key not in fields, "duplicate JAR manifest header")
        fields[key] = value
    require(fields.get("Implementation-Title") == identity["serviceName"]
            and fields.get("Implementation-Version") == identity["projectVersion"],
            "JAR identity mismatch")
    return fields


def check_application(root, app, identity):
    package = identity["basePackage"].replace(".", "/") + "/"
    seed_files = {
        f"i18n/{path.name}": path
        for path in sorted(Path("src/main/resources/i18n").glob("seed_*.properties"))
        if path.is_file() and re.fullmatch(r"seed_[a-z]{2,3}(?:_[A-Z]{2})?\.properties", path.name)
    }
    require({"i18n/seed_en.properties", "i18n/seed_pt_BR.properties"} <= seed_files.keys(),
            "missing required i18n seed resources")
    with ZipFile(root / app) as jar:
        jar_manifest(jar, identity)
        names = set(jar.namelist())
        resources = {"META-INF/MANIFEST.MF", "application.properties", "import.sql",
                     f"META-INF/{identity['gradleGroup']}_{identity['serviceName']}.kotlin_module",
                     *seed_files.keys()}
        for name in names:
            require(name.endswith("/") or name in resources
                    or (name.startswith(package) and name.endswith(".class")),
                    "unexpected application resource")
        require(jar.read("application.properties") == Path("src/main/resources/application.properties").read_bytes(),
                "packaged configuration differs from source")
        for resource_name, source_path in seed_files.items():
            require(resource_name in names and jar.read(resource_name) == source_path.read_bytes(),
                    "packaged i18n seed differs from source")
        status = jar.read(package + "shared/health/StatusResource.class")
        require(status[:4] == b"\xca\xfe\xba\xbe" and int.from_bytes(status[6:8], "big") == 65,
                "expected Java 21 application bytecode")

    # The API also contains CLI classes. Check the selected main, not class presence in app/.
    with ZipFile(root / GENERATED) as jar:
        main = jar.read("io/quarkus/runner/GeneratedMain.class")
        require(b"io/quarkus/runtime/Quarkus" in main and b"BootstrapFirstAdminMain" not in main
                and b"(Ljava/lang/Class;[Ljava/lang/String;)V" not in main,
                "unexpected application entrypoint")


def expected_files(root, identity):
    service, version = identity["serviceName"], identity["projectVersion"]
    require(re.fullmatch(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", service)
            and re.fullmatch(r"\d+\.\d+\.\d+(?:-[a-zA-Z0-9]+(?:[.-][a-zA-Z0-9]+)*)?", version, re.ASCII),
            "invalid artifact identity")
    app = f"app/{service}-{version}.jar"
    with ZipFile(root / RUNNER) as jar:
        headers = jar_manifest(jar, identity)
        require(headers["Main-Class"] == "io.quarkus.bootstrap.runner.QuarkusEntryPoint"
                and set(jar.namelist()) <= {"META-INF/", "META-INF/MANIFEST.MF"}, "invalid launcher")
        boot = set(headers["Class-Path"].split())
    require(boot and all(p.startswith("lib/boot/") for p in boot), "invalid boot classpath")
    libs = set()
    for coordinate in (root / DEPENDENCIES).read_text(encoding="utf-8").splitlines():
        group, artifact, classifier, kind, release = coordinate.split(":")
        suffix = "-" + classifier if classifier else ""
        name = f"{group}.{artifact}-{release}{suffix}.jar"
        require(kind == "jar" and re.fullmatch(r"[A-Za-z0-9_.+-]+\.jar", name),
                "unexpected dependency coordinate")
        path = "lib/boot/" + name
        libs.add(path if path in boot else "lib/main/" + name)
    require(boot < libs, "incomplete dependency inventory")
    index = (root / INDEX).read_bytes()
    # Cross-check the actual Quarkus classpath, even if a dependency row and its JAR both vanish.
    indexed = {path.decode() for path in re.findall(rb"(?:lib/main|app|quarkus)/[\w.+-]+\.jar", index)}
    require(indexed == (libs - boot) | {app, GENERATED, TRANSFORMED},
            "inconsistent Quarkus classpath")
    # Quarkus SerializedApplication v3: magic, version, UTF main class and classpath count.
    main = b"io.quarkus.runner.GeneratedMain"
    header = struct.pack(">IIH", 0xF0315432, 3, len(main)) + main + struct.pack(">H", len(indexed))
    require(index.startswith(header), "invalid Quarkus application index header")
    return libs | {app, GENERATED, TRANSFORMED, INDEX, RUNNER, DEPENDENCIES}, app


def inventory(root, identity):
    require(root.is_dir() and not root.is_symlink(), "invalid fast-jar directory")
    files = {}
    for path in root.rglob("*"):
        name = path.relative_to(root).as_posix()
        require(not path.is_symlink(), "linked fast-jar entry")
        if path.is_dir():
            require(name in {"app", "lib", "lib/main", "lib/boot", "quarkus"}, "unexpected directory")
        else:
            require(path.is_file() and path.stat().st_size, "invalid fast-jar entry")
            files[name] = path
    expected, app = expected_files(root, identity)
    require(files.keys() == expected, "missing or unexpected fast-jar file")
    check_application(root, app, identity)
    for name, path in files.items():
        if name.endswith(".jar"):
            with ZipFile(path) as jar:
                require(jar.namelist() and jar.testzip() is None, "damaged JAR")
                for entry in jar.namelist():
                    leaf = entry.rsplit("/", 1)[-1].lower()
                    require(not leaf.startswith(".env") and not leaf.endswith(
                        (".pem", ".key", ".p12", ".pfx", ".jks", ".hprof", ".log")),
                        "unexpected sensitive file in JAR")
    return {"quarkus-app/" + name: digest(path) for name, path in files.items()}


def inventory_digest(hashes):
    # Relative paths are ASCII and always use forward slashes, including on Windows.
    rows = (f"{hashes[name]}  {name}\n" for name in sorted(hashes))
    return hashlib.sha256("".join(rows).encode("ascii")).hexdigest()


def verify_archive(archive, checksum, hashes, extraction=None):
    require(digest(archive) == checksum, "archive checksum mismatch")
    remaining = hashes.copy()
    with tempfile.TemporaryDirectory(dir=archive.parent) as tmp, tarfile.open(archive, "r:gz") as bundle:
        for member in bundle:
            # Only extract previously validated regular files, once each.
            require(member.isfile() and member.name in remaining, "unexpected archive member")
            target = Path(tmp) / member.name
            target.parent.mkdir(parents=True, exist_ok=True)
            with bundle.extractfile(member) as src, target.open("xb") as dst:
                shutil.copyfileobj(src, dst)
            require(digest(target) == remaining.pop(member.name), "extracted file mismatch")
        require(not remaining, "incomplete archive")
        if extraction is not None:
            require(not extraction.exists() and not extraction.is_symlink(), "E2E directory already exists")
            (Path(tmp) / "quarkus-app").rename(extraction)


def package(root, output, identity, source):
    require(not output.exists() and not output.is_symlink(), "artifact directory already exists")
    hashes = inventory(root, identity)
    name = f"{identity['serviceName']}-{identity['projectVersion']}-jvm"
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        stage = Path(tmp) / "candidate"
        stage.mkdir()
        archive = stage / (name + ".tar.gz")
        with tarfile.open(archive, "w:gz", compresslevel=1) as bundle:
            for entry in sorted(hashes):
                path = root / entry.removeprefix("quarkus-app/")
                # Omit runner account names, timestamps and host permissions.
                info = tarfile.TarInfo(entry)
                info.size = path.stat().st_size
                with path.open("rb") as src:
                    bundle.addfile(info, src)
        checksum = digest(archive)
        # Keep the verified extraction for main push and release tag E2E, outside the candidate.
        extraction = output.parent / "e2e-app" if source["event"] in ("push", "tag") else None
        verify_archive(archive, checksum, hashes, extraction)
        manifest = dict(schemaVersion=1, serviceName=identity["serviceName"],
                        projectVersion=identity["projectVersion"], artifactType="jvm-fast-jar",
                        fileName=archive.name, sha256=checksum, inventorySha256=inventory_digest(hashes), **source)
        (stage / (archive.name + ".sha256")).write_text(
            f"{checksum}  {archive.name}\n", encoding="ascii", newline="\n")
        (stage / (name + ".json")).write_text(
            json.dumps(manifest, indent=2) + "\n", encoding="utf-8", newline="\n")
        stage.rename(output)
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--local", action="store_true", help="record a local, non-CI build")
    args = parser.parse_args()
    try:
        identity = json.loads(Path("template/identity.json").read_bytes())
        result = package(APP, OUTPUT, identity, provenance(args.local, identity["projectVersion"]))
        print(f"AQK8_JVM_FILE={result['fileName']} SHA256={result['sha256']} "
              f"INVENTORY_SHA256={result['inventorySha256']}")
        print("AQK8_JVM_PACKAGE=PASS")
    except InvalidCandidate as exc:
        sys.exit(f"AQK8_JVM_PACKAGE=FAIL ({exc})")
    except Exception as exc:
        # Never echo file contents, environment values or arbitrary entry names.
        sys.exit(f"AQK8_JVM_PACKAGE=FAIL ({type(exc).__name__})")
