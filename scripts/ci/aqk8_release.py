"""Trusted Woodpecker plugin entrypoint. Install separately, never run a checkout with secrets."""
import base64
from datetime import datetime
import hashlib
import http.client
import io
import json
import os
from pathlib import Path
import re
import sys
import tarfile
import time
from urllib.parse import urlsplit

LIMIT = 128 * 1024 * 1024
WEEK = 7 * 86400
RETRY_DELAYS = (1, 2)
TRANSIENT_STATUS = (500, 502, 503, 504)
VERSION = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
SHA = r"[a-f0-9]{40}"
HASH = r"[a-f0-9]{64}"
GATES = {"security-wake-x86", "quality-detekt", "quality-tests", "quality-coverage",
         "security-gitleaks", "security-opengrep", "security-trivy", "quality-summary",
         "integration-mongodb", "build-jvm"}


class Refused(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Refused(reason)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def archive_inventory(content):
    # Independently hash the approved archive itself, without extracting to disk.
    # Keep the canonical inventory contract identical to the packager and E2E.
    hashes = {}
    try:
        with tarfile.open(fileobj=io.BytesIO(content), mode="r:gz") as bundle:
            for member in bundle:
                parts = member.name.split("/")
                require(member.type == tarfile.REGTYPE and not member.sparse and member.size > 0
                        and len(parts) >= 2 and parts[0] == "quarkus-app"
                        and all(re.fullmatch(r"[A-Za-z0-9_.+-]+", p) and p not in (".", "..") for p in parts)
                        and "/".join(parts[1:-1]) in ("", "app", "lib/boot", "lib/main", "quarkus")
                        and member.name not in hashes, "invalid archive inventory entry")
                with bundle.extractfile(member) as stream:
                    hashes[member.name] = hashlib.file_digest(stream, "sha256").hexdigest()
    except (tarfile.TarError, EOFError, OSError, ValueError) as exc:
        raise Refused("invalid archive inventory") from exc
    require(hashes, "empty archive inventory")
    rows = (f"{hashes[name]}  {name}\n" for name in sorted(hashes))
    return sha256("".join(rows).encode("ascii"))


def request(origin, path, *, auth=None, data=None, missing=False):
    # No redirects, proxy, netrc or URLs supplied by the candidate.
    host = urlsplit(origin)
    require(host.scheme == "https" and host.hostname and not host.username and not host.password
            and not host.path and not host.query and not host.fragment, "invalid trusted origin")
    attempts = len(RETRY_DELAYS) + 1
    for attempt in range(attempts):
        conn = http.client.HTTPSConnection(host.hostname, host.port, timeout=45)
        try:
            headers = {"Authorization": auth} if auth else {}
            if data is not None:
                headers["Content-Type"] = "application/octet-stream"
            conn.request("GET" if data is None else "PUT", path, body=data, headers=headers)
            response = conn.getresponse()
            if response.status in TRANSIENT_STATUS and attempt < attempts - 1:
                time.sleep(RETRY_DELAYS[attempt])
                continue
            if data is not None:
                require(response.status in (201, 409), "upload rejected")
                return None  # A race or a previous partial run always requires readback.
            if response.status == 404 and missing:
                return None
            require(response.status == 200, "read rejected")
            content = response.read(LIMIT + 1)
            require(0 < len(content) <= LIMIT, "invalid download size")
            return content
        except (TimeoutError, OSError, http.client.HTTPException):
            if attempt >= attempts - 1:
                raise
            time.sleep(RETRY_DELAYS[attempt])
        finally:
            conn.close()


def one(items, name, state):
    matches = [item for item in items if item["name"] == name]
    require(len(matches) == 1 and matches[0]["state"] == state, "missing or invalid step")
    return matches[0]


def read_file(path):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= LIMIT, "invalid input")
    with path.open("rb") as stream:
        data = stream.read(LIMIT + 1)
    require(0 < len(data) <= LIMIT, "invalid input size")
    return data


class Publisher:
    def __init__(self, policy, event, number, attempt, commit, images=None):
        self.images = images
        self.event, self.number, self.attempt, self.commit = event, number, attempt, commit
        require(event == "tag" and number > 0 and attempt >= 0 and re.fullmatch(SHA, commit),
                "invalid invocation")
        self.gitea, self.ci = policy["gitea"], policy["woodpecker"]
        self.repo, self.service = policy["repository"], policy["service"]
        self.owner = self.repo.split("/")[0]
        self.repo_id = policy["repoId"]
        self.maintainers = policy["tagCreators"]
        require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._-]*", self.repo)
                and re.fullmatch(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", self.service)
                and type(self.repo_id) is int and self.repo_id > 0 and self.maintainers, "invalid installation")
        self.api = "/api/v1/repos/" + self.repo
        self.wp = f"/api/repos/{self.repo_id}"
        self.registry = f"/api/packages/{self.owner}/generic/"

    def forge(self, path, private=False):
        auth = "token " + os.environ["PLUGIN_PROTECTION_READ"] if private else None
        return json.loads(request(self.gitea, self.api + path, auth=auth))

    def woodpecker(self, path):
        return json.loads(request(self.ci, self.wp + path))

    def identity(self):
        repo = self.woodpecker("")
        require(repo["id"] == self.repo_id and repo["active"] is True and repo["full_name"] == self.repo
                and repo["forge_url"] == self.gitea + "/" + self.repo, "wrong CI repository")
        owner = json.loads(request(self.gitea, "/api/v1/users/" + self.owner))
        require(owner["login"] == self.owner and owner["visibility"] == "public", "unexpected owner visibility")
        repo = self.forge("")
        require(repo["full_name"] == self.repo and repo["has_packages"] is True and repo["private"] is False,
                "wrong package destination")
        main = self.forge("/branches/main")
        require(main["commit"]["id"] == self.commit and main["protected"] and main["enable_status_check"]
                and {"ci/woodpecker/pr/" + gate for gate in GATES} <= set(main["status_check_contexts"]),
                "unexpected main revision or protection")
        content = self.forge("/contents/template/identity.json?ref=" + self.commit)
        identity = json.loads(base64.b64decode(content["content"]))
        if self.images is not None:
            require(identity["imageName"] == self.images.image, "wrong image destination")
        version = identity["projectVersion"]
        require(identity["serviceName"] == self.service and re.fullmatch(VERSION + r"(?:-SNAPSHOT)?", version),
                "unsupported identity")
        return version

    def trigger(self, version):
        pipeline = self.woodpecker(f"/pipelines/{self.number}")
        require(pipeline["number"] == self.number and pipeline["rerun_count"] == self.attempt
                and pipeline["commit"] == self.commit and pipeline["event"] == "tag"
                and pipeline["status"] == "running", "inactive trigger")
        build = one(pipeline["workflows"], "build-jvm", "running")
        one(build["children"], "publish-release", "running")
        tag = "v" + version
        require(re.fullmatch(VERSION, version) and pipeline["ref"] == "refs/tags/" + tag
                and pipeline["sender"] in self.maintainers, "unauthorized release tag")
        target = self.forge("/tags/" + tag)
        require(target["name"] == tag and target["commit"]["sha"] == self.commit, "tag moved")
        # A single dedicated rule avoids interpreting ambiguous overlapping glob or regex policies.
        rules = self.forge("/tag_protections", private=True)
        require(len(rules) == 1 and rules[0]["name_pattern"] == "v*" and rules[0]["whitelist_teams"] in (None, [])
                and sorted(rules[0]["whitelist_usernames"]) == sorted(self.maintainers)
                and datetime.fromisoformat(rules[0]["updated_at"]).timestamp() <= pipeline["created"],
                "release tag protection unverified")
        return pipeline

    def check_version_floor(self, version):
        current = tuple(map(int, version.split(".")))
        for page in range(1, 21):
            records = self.forge(f"/tags?limit=50&page={page}")
            require(isinstance(records, list), "invalid tags response")
            for row in records:
                name = row.get("name") if isinstance(row, dict) else None
                if isinstance(name, str) and re.fullmatch("v" + VERSION, name):
                    other = tuple(map(int, name[1:].split(".")))
                    require(other <= current, "downgraded or reserved stable version")
            if len(records) < 50:
                return
        raise Refused("tags pagination exceeded")

    def producer(self, trigger):
        # Select one execution from the latest push contexts, never aggregate multiple builds.
        states = {}
        for page in range(1, 11):
            records = self.forge(f"/statuses/{self.commit}?sort=recentupdate&limit=50&page={page}")
            for row in records:
                states.setdefault(row["context"], row)
            if len(records) < 50:
                break
        else:
            raise Refused("incomplete statuses")
        prefix = "ci/woodpecker/push/"
        url = f"{self.ci}/repos/{self.repo_id}/pipeline/"
        summary = states.get(prefix + "quality-summary", {})
        match = re.fullmatch(re.escape(url) + r"([1-9][0-9]*)/[1-9][0-9]*", summary.get("target_url", ""))
        require(match, "producer missing")
        number = int(match[1])
        run = self.woodpecker(f"/pipelines/{number}")
        require(run["number"] == number and run["event"] == "push" and run["status"] == "success"
                and run["branch"] == "main" and run["ref"] == "refs/heads/main" and run["commit"] == self.commit
                and 0 < run["started"] <= run["finished"] <= trigger["created"], "unapproved producer")
        require({w["name"] for w in run["workflows"]} == GATES, "unexpected producer gates")
        for gate in GATES:
            workflow = one(run["workflows"], gate, "success")
            status = states.get(prefix + gate, {})
            require(status.get("status") == "success"
                    and status.get("target_url") == f"{url}{number}/{workflow['pid']}"
                    and workflow["started"] <= datetime.fromisoformat(status["created_at"]).timestamp()
                    <= trigger["created"]
                    and run["started"] <= workflow["started"] <= workflow["finished"] <= run["finished"],
                    "gate belongs to another execution or failed")
        return run

    def step_log(self, run, step):
        rows = self.woodpecker(f"/logs/{run['number']}/{step['id']}")
        require(isinstance(rows, list) and rows, "missing step logs")
        lines = []
        for row in rows:
            require(isinstance(row, dict) and row.get("step_id") == step["id"], "wrong log source")
            kind = row.get("type")
            require(type(kind) is int and kind in (0, 1, 2, 3, 4), "unknown log record type")
            # Woodpecker 3.15: stdout/stderr are text; exit-code, metadata and
            # progress are control records and cannot supply evidence markers.
            if kind not in (0, 1):
                continue
            data = row.get("data")
            # A nil Go byte slice is serialized as null; it contains no text.
            require("data" in row and (data is None or isinstance(data, str)), "invalid log data")
            try:
                lines.append(base64.b64decode(data or "", validate=True).decode("utf-8"))
            except (ValueError, UnicodeError):
                raise Refused("invalid encoded log text") from None
        return "\n".join(lines)

    def proof(self, run, archive):
        build = one(run["workflows"], "build-jvm", run["status"])
        for name in ("build-fast-jar", "prepare-http-e2e"):
            one(build["children"], name, "success")
        package = one(build["children"], "verify-and-package", "success")
        step = one(build["children"], "http-e2e-prod", "success")
        require(run["started"] <= package["started"] <= package["finished"]
                <= step["started"] <= step["finished"] <= time.time()
                and (run["status"] == "running" or step["finished"] <= run["finished"])
                and time.time() - step["finished"] < WEEK, "expired or stale HTTP test")
        log = self.step_log(run, step)
        matches = re.findall(r"^AQK8_HTTP_E2E=PASS SHA256=(" + HASH + r") INVENTORY_SHA256=(" + HASH
                             + r") EVIDENCE_SHA256=(" + HASH + r")\r?$", log, re.MULTILINE)
        require(len(matches) == 1 and "AQK8_HTTP_E2E=FAIL" not in log, "missing or conflicting HTTP proof")
        package_log = self.step_log(run, package)
        packaged = re.findall(r"^AQK8_JVM_FILE=([A-Za-z0-9_.-]+) SHA256=(" + HASH
                              + r") INVENTORY_SHA256=(" + HASH + r")\r?$", package_log, re.MULTILINE)
        require(packaged == [(archive, *matches[0][:2])] and "AQK8_JVM_PACKAGE=FAIL" not in package_log,
                "package and HTTP test disagree")
        return matches[0]

    def authorize(self):
        version = self.identity()
        trigger = self.trigger(version)
        self.producer(trigger)
        self.check_version_floor(version)
        require(type(trigger["rerun_count"]) is int and trigger["rerun_count"] >= 0, "invalid producer attempt")
        archive = f"{self.service}-{version}-jvm.tar.gz"
        proof = self.proof(trigger, archive)
        if self.images is not None:
            self.images.authorize(self, version, trigger, proof[1])
        return version, trigger["number"], trigger["rerun_count"], *proof

    def execute(self):
        approved = self.authorize()
        version, number, attempt, digest, inventory_hash, evidence_hash = approved
        base = f"{self.service}-{version}-jvm"
        archive = base + ".tar.gz"
        checksum = archive + ".sha256"
        manifest = base + ".json"
        target = f"{self.registry}{self.service}/{version}/"

        folder = Path("build/artifacts")
        require(not folder.is_symlink() and not folder.parent.is_symlink(), "linked workspace")
        evidence = read_file(Path("build/e2e-result.json"))
        content = read_file(folder / archive)
        sidecar = read_file(folder / checksum)
        meta = json.loads(read_file(folder / manifest))
        require("httpE2e" not in meta and {**meta, "httpE2e": "passed"} == json.loads(evidence),
                "candidate differs from HTTP evidence")
        require(sha256(evidence) == evidence_hash and sha256(content) == digest
                and sidecar == f"{digest}  {archive}\n".encode("ascii"), "candidate digest mismatch")
        meta = json.loads(evidence)
        require(meta.get("inventorySha256") == inventory_hash and meta.get("dirty") is False
                and all(type(meta.get(k)) is int for k in ("schemaVersion", "pipelineNumber", "pipelineReruns"))
                and meta == dict(
            schemaVersion=1, serviceName=self.service, projectVersion=version, artifactType="jvm-fast-jar",
            fileName=archive, sha256=digest, inventorySha256=inventory_hash, commitSha=self.commit,
            pipelineNumber=number, pipelineReruns=attempt, event="tag", dirty=False, httpE2e="passed"),
            "unapproved metadata")
        require(archive_inventory(content) == inventory_hash, "archive and HTTP inventory disagree")
        files = {archive: content, checksum: sidecar, manifest: evidence}
        # Read the entire destination before the first PUT. Write the completion manifest last.
        missing = []
        for name, data in files.items():
            current = request(self.gitea, target + name, missing=True)
            require(current is None or current == data, "conflicting destination")
            if current is None:
                missing.append(name)
        if self.images is not None:
            def approve():
                require(approved == self.authorize(), "approval changed")

            self.images.publish(self, approve)
        for name in missing:
            require(approved == self.authorize(), "approval changed")
            if self.images is not None:
                self.images.verify()
            credential = base64.b64encode((self.owner + ":" + os.environ["PLUGIN_RELEASE_WRITE"]).encode()).decode()
            request(self.gitea, target + name, data=files[name], auth="Basic " + credential)
            require(request(self.gitea, target + name) == files[name], "write verification failed")
        for name, data in files.items():
            require(request(self.gitea, target + name) == data, "download verification failed")
        require(approved == self.authorize(), "approval changed")
        if self.images is not None:
            self.images.verify()
            self.images.report(self, version, digest)
        print(f"AQK8_PACKAGES=PASS EVENT={self.event} PRODUCER={number}.{attempt} SHA256={digest}")


if __name__ == "__main__":
    try:
        # The isolated installation supplies its own policy. Never import code or policy from the workspace.
        require(sys.flags.isolated and len(sys.argv) == 1, "isolated plugin required")
        install = Path(__file__).resolve().parent
        sys.path.insert(0, str(install))
        sys.modules["aqk8_release"] = sys.modules[__name__]
        from aqk9_release import Images
        policy = json.loads((install / "publisher.json").read_bytes())
        event = os.environ["CI_PIPELINE_EVENT"]
        require(os.environ["CI_REPO"] == policy["repository"], "wrong repository")
        require(event == "tag" and "PLUGIN_RETAIN_WRITE" not in os.environ, "invalid credential boundary")
        Publisher(policy, event, int(os.environ["CI_PIPELINE_NUMBER"]),
                  int(os.environ.get("CI_PIPELINE_RERUNS") or "0"), os.environ["CI_COMMIT_SHA"],
                  Images(policy)).execute()
    except Refused as exc:
        sys.exit(f"AQK8_PACKAGES=FAIL ({exc})")
    except Exception as exc:
        sys.exit(f"AQK8_PACKAGES=FAIL ({type(exc).__name__})")
