"""Installed administrative entrypoint. No checkout imports or Git commands."""
import os
from pathlib import Path
import re
import shutil
import signal
import sys
import tempfile
from contextlib import chdir

INSTALL = Path("/opt/aqk")
SCRATCH = Path("/var/tmp/aqk-oci")
ASSETS = ("src/main/docker/Dockerfile.jvm", "src/main/docker/Dockerfile.native-arm64",
          "scripts/ci/AqkHttpE2e.java", "scripts/ci/AqkOciE2e.java", "scripts/ci/aqk8_mongodb_check.js",
          "db/migrations/V001__users_email_unique.js", "db/migrations/V002__user_credentials.js",
          "db/migrations/V003__auth_sessions.js", "db/migrations/V004__auth_sessions_user_index.js",
          "db/migrations/auth_session_indexes.js")
if __name__ == "__main__":
    if not sys.flags.isolated or Path(__file__).resolve() != INSTALL / "aqk9_worker.py" or len(sys.argv) != 1:
        sys.exit("AQK9_OCI=FAIL (installation)")
    sys.path.insert(0, str(INSTALL))

import aqk9_build as build
from aqk8_release import VERSION, Publisher, one, read_file, require, sha256
from aqk9_oci import document


def invocation(policy, env):
    require(env.get("CI_REPO") == policy["repository"] and env.get("CI_PIPELINE_EVENT") == "tag"
            and re.fullmatch(r"refs/tags/v" + VERSION, env.get("CI_COMMIT_REF", "")),
            "unauthorized context")
    require(not any(k.startswith("PLUGIN_") or k in ("DOCKER_AUTH_CONFIG", "GITEA_REGISTRY_TOKEN",
                                                     "AQK_TAG_POLICY_READ") for k in env), "unexpected setting")
    number, attempt = env.get("CI_PIPELINE_NUMBER", ""), env.get("CI_PIPELINE_RERUNS") or "0"
    require(re.fullmatch("[1-9][0-9]{0,17}", number) and re.fullmatch("0|[1-9][0-9]{0,8}", attempt),
            "invalid execution")
    return Publisher(policy, "tag", int(number), int(attempt), env["CI_COMMIT_SHA"])


def authorize(pub):
    version = pub.identity()
    run = pub.woodpecker(f"/pipelines/{pub.number}")
    tag = "v" + version
    require(re.fullmatch(VERSION, version) and run["event"] == "tag" and run["status"] == "running"
            and run["ref"] == "refs/tags/" + tag and run["sender"] in pub.maintainers
            and run["commit"] == pub.commit and run["number"] == pub.number
            and run["rerun_count"] == pub.attempt, "wrong active producer")
    target = pub.forge("/tags/" + tag)
    require(target["name"] == tag and target["commit"]["sha"] == pub.commit, "tag moved")
    pub.producer(run)
    pub.check_version_floor(version)
    children = one(run["workflows"], "build-jvm", "running")["children"]
    one(children, "build-oci-arm64", "running")
    for name in ("prepare-oci-workspace", "prepare-native-sources"):
        one(children, name, "success")
    _, inventory, evidence = pub.proof(run, f"{pub.service}-{version}-jvm.tar.gz")
    return version, inventory, evidence


def regular(path):
    require(path.is_file() and not path.is_symlink() and path.stat().st_nlink == 1, "unsafe input")


def stage_tree(source, target):
    # The shared checkout may contain links, devices, FIFOs or stale build outputs.
    require(source.is_dir() and not source.is_symlink(), "invalid source directory")
    target.mkdir(parents=True)
    for child in source.iterdir():
        dest = target / child.name
        if child.is_dir():
            stage_tree(child, dest)
        else:
            regular(child)
            shutil.copyfile(child, dest, follow_symlinks=False)
            regular(dest)


def checked(root, relative):
    current = root
    for part in Path(relative).parts:
        current = current / part
        require(not current.is_symlink(), "linked input path")
    require(current.resolve().is_relative_to(root), "input escape")
    return current


def stage(root, work, policy, proof):
    version, _, expected = proof
    evidence = checked(root, "build/e2e-result.json")
    regular(evidence)
    require(sha256(read_file(evidence)) == expected, "wrong JVM test evidence")
    # Only the installed Dockerfiles and lab scripts are used. Compare with
    # tracked inputs to require reinstallation when reviewed helpers change.
    for name in ASSETS:
        trusted = read_file(INSTALL / "assets" / name)
        actual = checked(root, name)
        regular(actual)
        require(trusted == read_file(actual), "unreviewed build helper")
        dest = work / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(trusted)
    for name in ("template/identity.json", "src/main/resources/application.properties"):
        src = checked(root, name)
        regular(src)
        dest = work / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(read_file(src))
    identity = document((work / "template/identity.json").read_bytes())
    require(identity["imageName"] == policy["image"] and identity["serviceName"] == policy["service"]
            and identity["projectVersion"] == version, "identity mismatch")
    for rel in (build.APP, build.INPUT):
        stage_tree(checked(root, rel), work / rel)


def main():
    import fcntl

    os.umask(0o077)
    policy = document(read_file(INSTALL / "publisher.json"))
    pub = invocation(policy, os.environ)
    os.environ.clear()
    os.environ.update(PATH="/usr/local/bin:/usr/bin:/bin", HOME="/tmp", LC_ALL="C")
    proof = authorize(pub)
    root = Path.cwd().resolve()
    check_output = checked(root, "build/oci")
    require(not check_output.exists(), "output already exists")
    for directory in (SCRATCH, build.PRIVATE):
        require(directory.is_dir(), "missing stage")
        require(directory.resolve() == directory and directory.stat().st_uid == 0
                and not directory.stat().st_mode & 0o022, "untrusted stage")
    lock = os.open(SCRATCH, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with tempfile.TemporaryDirectory(dir=SCRATCH, prefix=f"run-{pub.number}-{pub.attempt}-") as name:
            work = Path(name)
            stage(root, work, policy, proof)
            source = dict(commitSha=pub.commit, pipelineNumber=pub.number, pipelineReruns=pub.attempt)
            with chdir(work):
                build.execute(source, proof[1])
            require(authorize(pub) == proof, "producer changed")
            stage_tree(work / "build/oci", checked(root, "build/oci"))
    finally:
        os.close(lock)


def interrupt(*_):
    for sig in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, signal.SIG_IGN)
    raise InterruptedError()


if __name__ == "__main__":
    try:
        for sig in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
            signal.signal(sig, interrupt)
        main()
    except Exception as exc:
        sys.exit(f"AQK9_OCI=FAIL ({type(exc).__name__})")
