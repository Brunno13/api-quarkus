"""Run on the administrative Linux build host with disposable test resources."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import tempfile

MONGO = "mongo:8.0@sha256:d0d926f94df099bff534b7ee5b5986458131a22489dfff8664509af0c1e2ca9c"
JDK = "eclipse-temurin:21-jdk"
URI = "mongodb://aqk-mongo:27017/?directConnection=true&serverSelectionTimeoutMS=3000"
ROOT = Path(__file__).resolve().parents[2]
BAD = ("MISSING", "MISMATCH", "DUPLICATE")
GOOD = ("PRIMARY", "SWITCH", "RETIRED", "NO_HMAC", "STORE")
PROBE_UID = 65534
PROBE_GID = 65534


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def report(message):
    print("AQK9_" + message, flush=True)


def configuration(mode, database):
    require(mode in BAD + GOOD and re.fullmatch("api_quarkus_it_e2e_[1-9][0-9]{0,17}", database),
            "invalid_target")
    env = dict(QUARKUS_PROFILE="prod", QUARKUS_HTTP_HOST="127.0.0.1", QUARKUS_HTTP_PORT="18080",
               JWT_ISSUER="https://issuer.example.invalid", JWT_AUDIENCE="disposable-api",
               JWT_PUBLIC_KEY_LOCATION="/keys/a.pub", MONGODB_URI=URI, MONGODB_DATABASE=database,
               APP_AUTH_RATE_LIMIT_IDENTITY_MAX_ATTEMPTS="2" if mode == "PRIMARY" else "50",
               APP_AUTH_RATE_LIMIT_ORIGIN_MAX_ATTEMPTS="4" if mode == "PRIMARY" else "50",
               APP_AUTH_RATE_LIMIT_IDENTITY_WINDOW_SECONDS="300", APP_AUTH_RATE_LIMIT_ORIGIN_WINDOW_SECONDS="300")
    if mode != "MISSING":
        env["APP_AUTH_JWT_PRIVATE_KEY_PATH"] = "/keys/a.pem"
    if mode != "NO_HMAC":
        env["QUARKUS_CONFIG_LOCATIONS"] = "file:/keys/limit.properties"
    if mode == "MISMATCH":
        env["JWT_PUBLIC_KEY_LOCATION"] = "/keys/b.pub"
    if mode == "DUPLICATE":
        env["JWT_SECONDARY_PUBLIC_KEY_LOCATION"] = "/keys/a.pub"
    if mode in ("SWITCH", "RETIRED"):
        env["JWT_PUBLIC_KEY_LOCATION"] = "/keys/b.pub"
        env["APP_AUTH_JWT_PRIVATE_KEY_PATH"] = "/keys/b.pem"
    if mode == "SWITCH":
        env["JWT_SECONDARY_PUBLIC_KEY_LOCATION"] = "/keys/a.pub"
    return [arg for k, v in env.items() for arg in ("-e", f"{k}={v}")]


class Lab:
    def __init__(self, variant, image, app, sudo, *, root=ROOT, private=Path("/dev/shm")):
        require(variant in ("jvm", "native") and re.fullmatch("sha256:[0-9a-f]{64}", image), "image_id")
        self.variant, self.image, self.app = variant, image, app
        self.root, self.private = root, private
        self.run = str(secrets.randbelow(9 * 10**14) + 10**14)
        self.network = "aqk9-" + variant + "-" + self.run
        self.label = "aqk9.e2e=" + self.network
        self.db = "api_quarkus_it_e2e_" + self.run
        self.prefix = (["sudo", "-n"] if sudo else []) + ["docker", "--host", "unix:///var/run/docker.sock"]
        self.phase = "preflight"
        self.ids = []
        self.net_id = None

    def docker(self, *args, timeout=40):
        # Never echo Docker output, user-provided arguments or exception strings.
        proc = subprocess.run([*self.prefix, *args], stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=timeout)
        require(proc.returncode == 0, "docker_" + args[0])
        return proc.stdout.decode().strip()

    def create(self, role, *args):
        name = self.network + "-" + role
        query = ("ps", "-aq", "--no-trunc", "--filter", "label=" + self.label, "--filter", "name=^/" + name + "$")
        require(not self.docker(*query), "existing_container")
        try:
            cid = self.docker("create", "--pull=never", "--label", self.label, "--name", name,
                              "--log-driver=none", *args)
            require(re.fullmatch("[0-9a-f]{64}", cid), "container_id")
            self.ids.append(cid)
            return cid
        except Exception:
            # The daemon may have completed creation before the CLI was interrupted.
            cid = self.docker(*query)
            if re.fullmatch("[0-9a-f]{64}", cid) and cid not in self.ids:
                self.ids.append(cid)
            raise

    def cleanup(self):
        # Only resources created by this invocation, matched by ID and an unpredictable label.
        errors = 0
        residual = False
        for cid in reversed(self.ids.copy()):
            try:
                if self.docker("ps", "-aq", "--no-trunc", "--filter", "id=" + cid,
                               "--filter", "label=" + self.label) == cid:
                    self.docker("rm", "-fv", cid)
            except Exception:
                errors += 1
        try:
            if self.net_id and self.docker("network", "ls", "-q", "--no-trunc",
                                            "--filter", "label=" + self.label) == self.net_id:
                self.docker("network", "rm", self.net_id)
        except Exception:
            errors += 1
        # Inspect every resource class even if a prior removal or query failed.
        for command in (["ps", "-aq"], ["network", "ls", "-q"], ["volume", "ls", "-q"]):
            try:
                if self.docker(*command, "--filter", "label=" + self.label):
                    residual = True
            except Exception:
                errors += 1
        if errors:
            report(f"CLEANUP_ERRORS={errors}")
        require(not residual, "residual")
        require(not errors, "cleanup_failed")
        report("CLEANUP_PASS")

    def mongo(self):
        self.phase = "mongo"
        path = "/tmp/aqk-e2e-" + self.run
        cid = self.create("mongo", "--network", self.network, "--network-alias", "aqk-mongo",
                          "--tmpfs", "/data/db", "--tmpfs", "/data/configdb", "--tmpfs", "/tmp:rw,size=1g",
                          "--mount", f"type=bind,src={self.root}/db/migrations,dst=/migrations,readonly",
                          "--mount", f"type=bind,src={self.root}/scripts/ci/aqk8_mongodb_check.js,dst=/check.js,readonly",
                          "-e", "GLIBC_TUNABLES=glibc.pthread.rseq=1", "-e", "MONGOSH_DISABLE_TELEMETRY=1",
                          "-e", "CI_PIPELINE_NUMBER=" + self.run, "-e", "AQK_HTTP_E2E=1",
                          "-e", "MONGODB_DATABASE=" + self.db, "-e", "MONGODB_URI=" + URI,
                          "--entrypoint", "/bin/sh", MONGO, "-ec",
                          f"install -d -m 700 -o mongodb -g mongodb {path} && exec gosu mongodb "
                          f"mongod --bind_ip_all --dbpath {path} --logpath /tmp/mongod.log")
        self.docker("start", cid)
        self.phase = "mongo_ready"
        self.docker("exec", cid, "bash", "-ec",
                    """for i in {1..12}; do
                    timeout 6s mongosh --norc --nodb --quiet --eval \
                    'if (connect(process.env.MONGODB_URI).runCommand({ping:1}).ok !== 1) quit(1)' && exit 0
                    sleep 1
                    done
                    exit 1""", timeout=95)
        self.phase = "migrations"

        def apply(file, check="after"):
            self.docker("exec", "-e", "AQK_VERIFY_SCHEMA=" + check, cid,
                        "mongosh", "--norc", "--nodb", "--quiet", "--file", file)

        apply("/check.js", "before")
        migrations_dir = self.root / "db/migrations"
        migration_files = []
        expected_num = 1
        for entry in sorted(migrations_dir.iterdir(), key=lambda p: p.name):
            if entry.name == "auth_session_indexes.js":
                require(entry.is_file() and not entry.is_symlink(), "invalid_migrations")
                continue
            match = re.fullmatch(r"V([0-9]{3})__[a-z0-9_]+\.js", entry.name)
            require(match is not None and entry.is_file() and not entry.is_symlink(), "invalid_migrations")
            require(int(match.group(1)) == expected_num, "non_sequential_migrations")
            expected_num += 1
            migration_files.append(entry.name)
        require(len(migration_files) >= 4 and migration_files[0] == "V001__users_email_unique.js",
                "missing_migrations")
        for i in (1, 2):
            for name in migration_files:
                apply("/migrations/" + name)
            apply("/check.js")
            report(f"MIGRATIONS_{i}_PASS")
        return cid

    @contextmanager
    def attached(self, cid):
        # Capture only in memory. Never pass application logs back to the calling terminal.
        proc = subprocess.Popen([*self.prefix, "start", "-ai", cid], stdin=subprocess.PIPE,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        try:
            yield proc
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=4)
                except subprocess.TimeoutExpired:
                    proc.kill()
            proc.wait()
            proc.stdin.close()
            proc.stdout.close()

    def receive(self, probe, expected):
        if sys.platform != "linux":
            return self.read_event(probe, expected)

        # A wall-clock check around readline would still hang on an incomplete line.
        def deadline(*_):
            raise TimeoutError()

        previous = signal.signal(signal.SIGALRM, deadline)
        try:
            signal.alarm(210)
            self.read_event(probe, expected)
        finally:
            signal.alarm(0)
            signal.signal(signal.SIGALRM, previous)

    def read_event(self, probe, expected):
        while True:
            line = probe.stdout.readline(8192)
            require(line, "probe_closed")
            require(line.endswith(b"\n"), "invalid_probe_line")
            if not line.startswith(b"AQK9_"):
                continue
            event = line.decode().strip()[5:]
            if re.fullmatch(r"FAIL=[a-zA-Z0-9_-]+:[A-Za-z0-9]+:[0-9]+", event):
                report(event)
            require(event == expected, "unexpected_probe_event")
            report(event)
            return

    def send(self, probe, data):
        probe.stdin.write(data + b"\n")
        probe.stdin.flush()

    def scenario(self, mode, probe, client, mongo, keys):
        self.phase = mode
        self.receive(probe, ("REJECT_" if mode in BAD else "START_") + mode)
        cid = self.create(mode.lower(), "--network", "container:" + client, "--platform", "linux/arm64",
                          "--mount", f"type=bind,src={keys},dst=/keys,readonly", *configuration(mode, self.db), self.image)
        with ThreadPoolExecutor(1) as pool, self.attached(cid) as api:
            logs = pool.submit(api.stdout.read, 2_000_001)
            try:
                if mode in BAD:
                    require(api.wait(timeout=150) != 0, "invalid_startup")
                    require(self.docker("inspect", "-f", "{{.State.ExitCode}}", cid) == "1", "startup_exit")
                else:
                    self.send(probe, b"STARTED")
                    self.receive(probe, "HEALTH_PASS")
                    if mode == "PRIMARY":
                        for event in ("HTTP_LOGIN_JWT_RATE_LIMIT=PASS", "RBAC_PASS", "HMAC_COUNTERS_TTL_PASS"):
                            self.receive(probe, event)
                    if mode == "SWITCH":
                        self.receive(probe, "HTTP_SESSIONS=PASS")
                    if mode == "RETIRED":
                        self.receive(probe, "KID_ROTATION_PASS")
                    if mode == "STORE":
                        self.receive(probe, "STOP_MONGO")
                        self.docker("stop", "-t", "5", mongo)
                        require(self.docker("inspect", "-f", "{{.State.Running}}", mongo) == "false", "mongo_active")
                        self.send(probe, b"OFFLINE")
                    self.receive(probe, "STOP")
                    require(api.poll() is None, "unexpected_exit")
                    self.docker("stop", "-t", "8", cid)
                    api.wait(timeout=15)
                output = logs.result(timeout=10)
                require(0 < len(output) <= 2_000_000, "log_size")
                self.send(probe, base64.b64encode(output))
                self.receive(probe, mode + "_PASS" if mode in BAD else "LOG_PASS")
                if mode in ("STORE", "NO_HMAC"):
                    self.receive(probe, "STORE_CLOSED_PASS" if mode == "STORE" else "NO_HMAC_PASS")
            finally:
                if api.poll() is None:
                    self.docker("stop", "-t", "2", cid)
                    api.wait(timeout=10)

    def execute(self):
        expected = "185" if self.variant == "jvm" else "1001"
        require(self.docker("image", "inspect", "-f", "{{.Os}}/{{.Architecture}}:{{.Config.User}}",
                            self.image) == "linux/arm64:" + expected, "platform_user")
        require(self.docker("image", "inspect", "-f", "{{.Id}}", self.image) == self.image, "image_drift")
        report("IMAGE=" + self.image)
        service = json.loads((self.root / "template/identity.json").read_bytes())["serviceName"]
        require(re.fullmatch("[a-z][a-z0-9-]*", service), "service")
        self.phase = "network"
        try:
            query = ("network", "ls", "-q", "--no-trunc", "--filter", "label=" + self.label,
                     "--filter", "name=^" + self.network + "$")
            require(not self.docker(*query), "existing_network")
            try:
                self.net_id = self.docker("network", "create", "--internal", "--label", self.label, self.network)
            except Exception:
                found = self.docker(*query)
                if re.fullmatch("[0-9a-f]{64}", found):
                    self.net_id = found
                raise
            require(re.fullmatch("[a-f0-9]{64}", self.net_id)
                    and self.docker("network", "inspect", "-f", "{{.Internal}}", self.net_id) == "true", "isolation")
            with tempfile.TemporaryDirectory(prefix=self.network, dir=self.private) as private:
                keys = Path(private, "keys")
                keys.mkdir()
                keys.chmod(0o755)
                probe_uid = PROBE_UID if os.getuid() == 0 else os.getuid()
                probe_gid = PROBE_GID if os.getgid() == 0 else os.getgid()
                if os.getuid() == 0:
                    os.chown(keys, probe_uid, probe_gid)
                mongo = self.mongo()
                self.phase = "probe"
                client = self.create("probe", "--network", self.network, "-i",
                                     "--cap-drop=ALL", "--security-opt=no-new-privileges",
                                     "--user", f"{probe_uid}:{probe_gid}", "-e", "HOME=/tmp",
                                     "-e", "MONGODB_DATABASE=" + self.db, "--tmpfs", "/tmp:rw,exec",
                                     "--mount", f"type=bind,src={keys},dst=/keys",
                                     "--mount", f"type=bind,src={self.app},dst=/app,readonly",
                                     "--mount", f"type=bind,src={self.root}/scripts/ci,dst=/probe,readonly",
                                     "--entrypoint", "bash", JDK,
                                     "-ec", """umask 022
                                     cp='/app/lib/boot/*:/app/lib/main/*'
                                     javac -proc:none -cp "$cp" -d /tmp /probe/AqkHttpE2e.java /probe/AqkOciE2e.java
                                     exec timeout 800s java -cp "/tmp:$cp" AqkOciE2e "$1" "$2" """,
                                     "probe", self.run, service)
                with self.attached(client) as probe:
                    self.receive(probe, "SEED_PASS")
                    for mode in BAD + GOOD:
                        self.scenario(mode, probe, client, mongo, keys)
                    self.receive(probe, "DONE")
                    require(probe.wait(timeout=15) == 0, "probe_exit")
        finally:
            self.cleanup()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("variant", choices=("jvm", "native"))
    p.add_argument("image")
    p.add_argument("app", type=Path)
    p.add_argument("--sudo", action="store_true")
    args = p.parse_args()
    if sys.platform != "linux" or subprocess.check_output(
            ["findmnt", "-n", "-o", "FSTYPE", "-T", "/dev/shm"], text=True).strip() != "tmpfs":
        p.error("The isolated probe requires Linux with tmpfs at /dev/shm")
    lab = Lab(args.variant, args.image, args.app.resolve(strict=True), args.sudo)

    def interrupt(signum, frame):
        signal.signal(signum, signal.SIG_IGN)
        raise RuntimeError("interrupted")

    for sig in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, interrupt)
    try:
        lab.execute()
    except Exception as exc:
        reason = str(exc) if type(exc) is RuntimeError and re.fullmatch("[a-z_]+", str(exc)) else type(exc).__name__
        report(f"FAILED={lab.phase}:{reason}")
        return 1
    report("PASS=" + args.variant)
    return 0


if __name__ == "__main__":
    sys.exit(main())
