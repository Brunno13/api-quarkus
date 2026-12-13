"""Exercise approval and byte promotion without credentials or network access."""
import base64
from datetime import datetime, timezone
from contextlib import chdir
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import aqk8_release as release

POLICY = dict(gitea="https://forge.invalid", woodpecker="https://ci.invalid", repository="org/demo",
              repoId=8, service="demo", tagCreators=["maintainer"])
SHA = "1" * 40
VERSION = "1.0.0"
FILE = "demo-1.0.0-jvm.tar.gz"
ROOT = "/api/packages/org/generic/"
CANDIDATE = ROOT + "demo-candidate/" + SHA + ".42.1/"
FINAL = ROOT + "demo/1.0.0/"


def encode(value):
    return json.dumps(value).encode()


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.enterContext(chdir(tmp.name))
        self.enterContext(patch("builtins.print"))
        self.enterContext(patch.dict(os.environ, PLUGIN_RETAIN_WRITE="fixture", PLUGIN_RELEASE_WRITE="fixture",
                                     PLUGIN_PROTECTION_READ="fixture"))
        self.enterContext(patch.object(release, "request", side_effect=self.request))
        self.now = int(time.time())
        self.contents = b"exact bytes from the producer"
        digest = release.sha256(self.contents)
        self.meta = dict(schemaVersion=1, serviceName="demo", projectVersion=VERSION, artifactType="jvm-fast-jar",
                         fileName=FILE, sha256=digest, inventorySha256="a" * 64, commitSha=SHA,
                         pipelineNumber=42, pipelineReruns=1, event="push", dirty=False)
        self.evidence = encode({**self.meta, "httpE2e": "passed"})
        self.files = {FILE: self.contents, FILE + ".sha256": f"{digest}  {FILE}\n".encode(),
                      "demo-1.0.0-jvm.json": self.evidence}
        self.store = {CANDIDATE + k: v for k, v in self.files.items()}
        self.writes = []
        self.producer = dict(number=42, rerun_count=1, status="success", event="push", commit=SHA,
                             branch="main", ref="refs/heads/main", started=self.now - 500,
                             finished=self.now - 100, workflows=[])
        self.statuses = []
        for n, gate in enumerate(sorted(release.GATES), 1):
            self.producer["workflows"].append(dict(name=gate, pid=n, state="success", started=self.now - 499,
                                                    finished=self.now - 101, children=[]))
            self.statuses.append(dict(context="ci/woodpecker/push/" + gate, status="success",
                                      created_at=datetime.fromtimestamp(self.now - 100, timezone.utc).isoformat(),
                                      target_url=f"https://ci.invalid/repos/8/pipeline/42/{n}"))
        self.build = self.producer["workflows"][0]
        self.build["children"] = [dict(name=step, state="success", id=i, started=self.now - 400, finished=self.now - 300)
                                  for i, step in enumerate(("build-fast-jar", "verify-and-package",
                                                           "prepare-http-e2e", "http-e2e-prod", "retain-candidate"), 1)]
        self.trigger = dict(number=43, rerun_count=0, status="running", event="tag", commit=SHA,
                            ref="refs/tags/v1.0.0", sender="maintainer", created=self.now - 60,
                            workflows=[dict(name="build-jvm", state="running",
                                            children=[dict(name="promote-release", state="running")])])
        self.rules = [dict(name_pattern="v*", whitelist_teams=[], whitelist_usernames=["maintainer"],
                           updated_at="2020-01-01T00:00:00Z")]
        self.owner = dict(login="org", visibility="public")
        self.main = dict(commit={"id": SHA}, protected=True, enable_status_check=True,
                         status_check_contexts=["ci/woodpecker/pr/" + gate for gate in release.GATES])
        self.tag = dict(name="v1.0.0", commit={"sha": SHA})
        self.identity = dict(serviceName="demo", projectVersion=VERSION)
        line = f"AQK8_HTTP_E2E=PASS SHA256={digest} EVIDENCE_SHA256={release.sha256(self.evidence)}"
        self.logs = [dict(step_id=4, data=base64.b64encode(s.encode()).decode()) for s in ("ready", line)]
        self.build["children"][1]["finished"] = self.now - 400
        self.packaged = [dict(step_id=2, data=base64.b64encode(f"AQK8_JVM_FILE={FILE} SHA256={digest}".encode()).decode())]
        self.promote = release.Publisher(POLICY, "tag", 43, 0, SHA)
        self.break_at = self.corrupt = None

    def request(self, origin, path, *, auth=None, data=None, missing=False):
        if origin == POLICY["woodpecker"]:
            self.assertIsNone(auth)
            return encode({"/api/repos/8": dict(id=8, full_name="org/demo", active=True,
                                                 forge_url="https://forge.invalid/org/demo"),
                           "/api/repos/8/pipelines/43": self.trigger,
                           "/api/repos/8/pipelines/42": self.producer, "/api/repos/8/logs/42/4": self.logs,
                           "/api/repos/8/logs/42/2": self.packaged}[path])
        self.assertEqual(origin, POLICY["gitea"])
        if path.startswith(ROOT):
            if data is not None:
                self.assertTrue(auth.startswith("Basic "))
                self.assertNotIn(path, self.store)
                if path == self.break_at:
                    raise TimeoutError()
                self.writes.append(path)
                self.store[path] = b"changed" if self.corrupt == path else data
                return
            self.assertIsNone(auth)
            if path not in self.store and not missing:
                raise release.Refused("unavailable")
            return self.store.get(path)
        if path == "/api/v1/users/org":
            return encode(self.owner)
        route = path.removeprefix("/api/v1/repos/org/demo")
        self.assertEqual(auth is not None, route == "/tag_protections")
        return encode({"": dict(full_name="org/demo", has_packages=True, private=False),
                       "/branches/main": self.main, "/tags/v1.0.0": self.tag, "/tag_protections": self.rules,
                       "/contents/template/identity.json?ref=" + SHA:
                           dict(content=base64.b64encode(encode(self.identity)).decode()),
                       "/statuses/" + SHA + "?sort=recentupdate&limit=50&page=1": self.statuses}[route])

    def test_retain_then_promote_without_workspace(self):
        self.store.clear()
        folder = Path("build/artifacts")
        folder.mkdir(parents=True)
        for name, data in self.files.items():
            (folder / name).write_bytes(encode(self.meta) if name.endswith(".json") else data)
        Path("build/e2e-result.json").write_bytes(self.evidence)
        self.producer["status"] = self.build["state"] = self.build["children"][-1]["state"] = "running"
        release.Publisher(POLICY, "push", 42, 1, SHA).execute()
        self.assertEqual(self.store, {CANDIDATE + k: v for k, v in self.files.items()})
        self.producer["status"] = self.build["state"] = self.build["children"][-1]["state"] = "success"
        Path("build").rename("unavailable")
        self.promote.execute()
        self.assertEqual([self.store[FINAL + k] for k in self.files], list(self.files.values()))
        self.promote.execute()
        self.assertEqual(len(self.writes), 6)

    def test_reject_stale_or_unapproved_inputs(self):
        for obj, field, bad in [
                (self.statuses[0], "target_url", "https://ci.invalid/repos/8/pipeline/41/1"),
                (self.statuses[0], "created_at", "2020-01-01T00:00:00Z"),
                (self.statuses[0], "status", "pending"), (self.statuses[1], "status", "failure"),
                (self.producer, "rerun_count", 2), (self.producer, "commit", "2" * 40),
                (self.producer, "event", "pull_request"), (self.producer, "ref", "refs/heads/other"),
                (self.producer, "status", "failure"), (self.producer["workflows"][1], "state", "skipped"),
                (self.trigger, "event", "push"), (self.trigger, "event", "pull_request"),
                (self.trigger, "ref", "refs/tags/v1.0.1"), (self.trigger, "sender", "other"),
                (self.rules[0], "name_pattern", "test*"), (self.rules[0], "whitelist_teams", ["all"]),
                (self.rules[0], "updated_at", "2099-01-01T00:00:00Z"), (self.owner, "visibility", "private"),
                (self.main, "protected", False), (self.main, "commit", {"id": "2" * 40}),
                (self.tag, "commit", {"sha": "2" * 40}), (self.identity, "projectVersion", "1.0.0-SNAPSHOT"),
                (self.build["children"][3], "state", "failure"), (self.logs[1], "step_id", 3),
                (self.store, CANDIDATE + FILE, b"altered"), (self.store, CANDIDATE + FILE + ".sha256", b"bad"),
                (self.store, CANDIDATE + "demo-1.0.0-jvm.json", b"{}")]:
            with self.subTest(field=field, bad=bad), patch.dict(obj, {field: bad}):
                with self.assertRaises(release.Refused):
                    self.promote.execute()
                self.assertFalse(self.writes)

    def test_missing_proof_and_expiration(self):
        for attr in ("rules", "logs", "statuses", "packaged"):
            with self.subTest(attr=attr), patch.object(self, attr, []), self.assertRaises(release.Refused):
                self.promote.execute()
        with patch("time.time", return_value=self.now + release.WEEK), self.assertRaises(release.Refused):
            self.promote.execute()
        self.store.clear()
        with self.assertRaises(release.Refused):
            self.promote.execute()
        self.assertFalse(self.writes)

    def test_resume_partial_and_verify_download(self):
        self.break_at = FINAL + FILE + ".sha256"
        with self.assertRaises(TimeoutError):
            self.promote.execute()
        self.assertEqual(self.writes, [FINAL + FILE])
        self.break_at = None
        self.promote.execute()
        self.assertEqual(self.writes, [FINAL + k for k in self.files])
        self.assertEqual(self.store[FINAL + FILE], self.contents)

    def test_conflict_before_writing_and_corrupt_readback(self):
        self.store[FINAL + FILE + ".sha256"] = b"preexisting"
        with self.assertRaisesRegex(release.Refused, "conflicting"):
            self.promote.execute()
        self.assertFalse(self.writes)
        del self.store[FINAL + FILE + ".sha256"]
        self.corrupt = FINAL + FILE
        with self.assertRaisesRegex(release.Refused, "verification"):
            self.promote.execute()
        self.assertEqual(self.writes, [FINAL + FILE])


class TransportTest(unittest.TestCase):
    def test_fail_closed_on_redirect_auth_error_or_oversize(self):
        with patch("http.client.HTTPSConnection") as connection, patch.object(release, "LIMIT", 8):
            response = connection.return_value.getresponse.return_value
            for status in (301, 302, 307, 308, 401, 403, 404, 500):
                response.status = status
                with self.subTest(status=status), self.assertRaises(release.Refused):
                    release.request(POLICY["gitea"], "/file")
            response.status = 404
            self.assertIsNone(release.request(POLICY["gitea"], "/file", missing=True))
            response.status = 200
            response.read.return_value = b"x" * 9
            with self.assertRaises(release.Refused):
                release.request(POLICY["gitea"], "/file")
            with self.assertRaises(release.Refused):
                release.request("http://forge.invalid", "/file")

    def test_untrusted_events_and_file_limit(self):
        for event in ("pull_request", "manual", "deployment"):
            with self.assertRaises(release.Refused):
                release.Publisher(POLICY, event, 42, 0, SHA)
        with tempfile.TemporaryDirectory() as folder, patch.object(release, "LIMIT", 8):
            file = Path(folder) / "fixture"
            file.write_bytes(b"x" * 8)
            self.assertEqual(len(release.read_file(file)), 8)
            file.write_bytes(b"x" * 9)
            with self.assertRaises(release.Refused):
                release.read_file(file)


if __name__ == "__main__":
    unittest.main()
