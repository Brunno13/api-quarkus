"""Exercise direct tag release approval and byte promotion without credentials or network access."""
import base64
from datetime import datetime, timezone
from contextlib import chdir
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest
from unittest.mock import patch

import aqk8_release as release
import aqk8_jvm as jvm

POLICY = dict(gitea="https://forge.invalid", woodpecker="https://ci.invalid", repository="org/demo",
              repoId=8, service="demo", tagCreators=["maintainer"])
SHA = "1" * 40
VERSION = "1.0.0"
FILE = "demo-1.0.0-jvm.tar.gz"
ROOT = "/api/packages/org/generic/"
FINAL = ROOT + "demo/1.0.0/"


def encode(value):
    return json.dumps(value).encode()


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.enterContext(chdir(tmp.name))
        self.enterContext(patch("builtins.print"))
        self.enterContext(patch.dict(os.environ, PLUGIN_RELEASE_WRITE="fixture", PLUGIN_PROTECTION_READ="fixture"))
        self.enterContext(patch.object(release, "request", side_effect=self.request))
        self.now = int(time.time())
        # A real gzip tar, including a PAX long path, not opaque placeholder bytes.
        entries = {"quarkus-app/quarkus-run.jar": b"runner fixture",
                   "quarkus-app/lib/main/" + "long-dependency-" * 7 + "1.jar": b"dependency fixture"}
        stream = io.BytesIO()
        with tarfile.open(fileobj=stream, mode="w:gz") as bundle:
            for name, data in entries.items():
                info = tarfile.TarInfo(name)
                info.size = len(data)
                bundle.addfile(info, io.BytesIO(data))
        self.contents = stream.getvalue()
        self.inventory = jvm.inventory_digest({name: release.sha256(data) for name, data in entries.items()})
        digest = release.sha256(self.contents)
        self.meta = dict(schemaVersion=1, serviceName="demo", projectVersion=VERSION, artifactType="jvm-fast-jar",
                         fileName=FILE, sha256=digest, inventorySha256=self.inventory, commitSha=SHA,
                         pipelineNumber=43, pipelineReruns=0, event="tag", dirty=False)
        self.evidence = encode({**self.meta, "httpE2e": "passed"})
        self.files = {FILE: self.contents, FILE + ".sha256": f"{digest}  {FILE}\n".encode(),
                      "demo-1.0.0-jvm.json": self.evidence}
        self.store = {}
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
        self.build = dict(name="build-jvm", state="running", children=[
            dict(name=step, state="success", id=i, started=self.now - 400, finished=self.now - 300)
            for i, step in enumerate(("build-fast-jar", "verify-and-package", "prepare-http-e2e", "http-e2e-prod"), 1)
        ] + [dict(name="publish-release", state="running", id=5, started=self.now - 200, finished=0)])
        self.build["children"][1]["finished"] = self.now - 400
        self.trigger = dict(number=43, rerun_count=0, status="running", event="tag", commit=SHA,
                            ref="refs/tags/v1.0.0", sender="maintainer", created=self.now - 60,
                            started=self.now - 450, workflows=[self.build])
        self.rules = [dict(name_pattern="v*", whitelist_teams=[], whitelist_usernames=["maintainer"],
                           updated_at="2020-01-01T00:00:00Z")]
        self.owner = dict(login="org", visibility="public")
        self.main = dict(commit={"id": SHA}, protected=True, enable_status_check=True,
                         status_check_contexts=["ci/woodpecker/pr/" + gate for gate in release.GATES])
        self.tag = dict(name="v1.0.0", commit={"sha": SHA})
        self.tags = [dict(name="v1.0.0"), dict(name="v0.9.0")]
        self.identity = dict(serviceName="demo", projectVersion=VERSION)
        line = self.http_line(self.inventory)
        self.logs = [dict(step_id=4, type=0, data=base64.b64encode(s.encode()).decode()) for s in ("ready", line)]
        self.packaged = [dict(step_id=2, type=0, data=self.package_line(self.inventory))]
        self.write_workspace()
        self.promote = release.Publisher(POLICY, "tag", 43, 0, SHA)
        self.break_at = self.corrupt = None

    def write_workspace(self):
        folder = Path("build/artifacts")
        folder.mkdir(parents=True, exist_ok=True)
        for name, data in self.files.items():
            (folder / name).write_bytes(encode(self.meta) if name.endswith(".json") else data)
        Path("build/e2e-result.json").write_bytes(self.evidence)

    def http_line(self, inventory):
        return (f"AQK8_HTTP_E2E=PASS SHA256={self.meta['sha256']} INVENTORY_SHA256={inventory} "
                f"EVIDENCE_SHA256={release.sha256(self.evidence)}")

    def package_line(self, inventory):
        return base64.b64encode((f"AQK8_JVM_FILE={FILE} SHA256={self.meta['sha256']} "
                                 f"INVENTORY_SHA256={inventory}").encode()).decode()

    def request(self, origin, path, *, auth=None, data=None, missing=False):
        if origin == POLICY["woodpecker"]:
            self.assertIsNone(auth)
            return encode({"/api/repos/8": dict(id=8, full_name="org/demo", active=True,
                                                 forge_url="https://forge.invalid/org/demo"),
                           "/api/repos/8/pipelines/43": self.trigger,
                           "/api/repos/8/pipelines/42": self.producer,
                           "/api/repos/8/logs/43/4": self.logs,
                           "/api/repos/8/logs/43/2": self.packaged}[path])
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
                       "/branches/main": self.main, "/tags/v1.0.0": self.tag,
                       "/tags?limit=50&page=1": self.tags, "/tag_protections": self.rules,
                       "/contents/template/identity.json?ref=" + SHA:
                           dict(content=base64.b64encode(encode(self.identity)).decode()),
                       "/statuses/" + SHA + "?sort=recentupdate&limit=50&page=1": self.statuses}[route])

    def test_publish_directly_on_tag_is_idempotent(self):
        self.promote.execute()
        self.assertEqual([self.store[FINAL + k] for k in self.files], list(self.files.values()))
        self.promote.execute()
        self.assertEqual(len(self.writes), 3)

    def test_reject_downgrade_tag(self):
        self.tags.append(dict(name="v1.0.1"))
        with self.assertRaisesRegex(release.Refused, "downgraded or reserved"):
            self.promote.execute()
        self.assertFalse(self.writes)

    def test_version_floor_edge_cases_and_pagination(self):
        for tags in ([], [dict(name="v1.0.0")], [dict(name="archive-2026"), dict(name="v0.9.9"), dict(name="v1.0.0-rc.1")]):
            with self.subTest(tags=tags), patch.object(self.promote, "forge", return_value=tags):
                self.promote.check_version_floor("1.0.0")
        page1 = [dict(name=f"archive-{i}") for i in range(50)]
        page2 = [dict(name="v1.0.1")]
        with patch.object(self.promote, "forge", side_effect=[page1, page2]) as forge:
            with self.assertRaisesRegex(release.Refused, "downgraded or reserved"):
                self.promote.check_version_floor("1.0.0")
            self.assertEqual(forge.call_count, 2)
        with patch.object(self.promote, "forge", return_value=page1) as forge:
            with self.assertRaisesRegex(release.Refused, "pagination exceeded"):
                self.promote.check_version_floor("1.0.0")
            self.assertEqual(forge.call_count, 20)

    def test_entrypoint_credential_boundary(self):
        source_dir = Path(release.__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            install = Path(tmp)
            for name in ("aqk8_release.py", "aqk9_oci.py", "aqk9_registry.py", "aqk9_release.py"):
                shutil.copyfile(source_dir / name, install / name)
            (install / "publisher.json").write_bytes(encode({**POLICY, "image": "demo"}))
            base = dict(PATH=os.environ.get("PATH", ""), CI_REPO=POLICY["repository"],
                        CI_PIPELINE_NUMBER="43", CI_COMMIT_SHA=SHA)
            for extra in (dict(CI_PIPELINE_EVENT="push"),
                          dict(CI_PIPELINE_EVENT="pull_request"),
                          dict(CI_PIPELINE_EVENT="tag", PLUGIN_RETAIN_WRITE="fixture")):
                proc = subprocess.run([sys.executable, "-I", "-B", str(install / "aqk8_release.py")],
                                      env={**base, **extra}, capture_output=True, text=True)
                self.assertEqual(proc.returncode, 1)
                self.assertIn("invalid credential boundary", proc.stderr + proc.stdout)

    def test_reject_stale_or_unapproved_inputs(self):
        for obj, field, bad in [
                (self.statuses[0], "target_url", "https://ci.invalid/repos/8/pipeline/41/1"),
                (self.statuses[0], "created_at", "2020-01-01T00:00:00Z"),
                (self.statuses[0], "status", "pending"), (self.statuses[1], "status", "failure"),
                (self.producer, "commit", "2" * 40),
                (self.producer, "event", "pull_request"), (self.producer, "ref", "refs/heads/other"),
                (self.producer, "status", "failure"), (self.producer["workflows"][1], "state", "skipped"),
                (self.trigger, "event", "push"), (self.trigger, "event", "pull_request"),
                (self.trigger, "ref", "refs/tags/v1.0.1"), (self.trigger, "sender", "other"),
                (self.trigger, "rerun_count", 2),
                (self.rules[0], "name_pattern", "test*"), (self.rules[0], "whitelist_teams", ["all"]),
                (self.rules[0], "updated_at", "2099-01-01T00:00:00Z"), (self.owner, "visibility", "private"),
                (self.main, "protected", False), (self.main, "commit", {"id": "2" * 40}),
                (self.tag, "commit", {"sha": "2" * 40}), (self.identity, "projectVersion", "1.0.0-SNAPSHOT"),
                (self.build["children"][3], "state", "failure"), (self.logs[1], "step_id", 3)]:
            with self.subTest(field=field, bad=bad), patch.dict(obj, {field: bad}):
                with self.assertRaises(release.Refused):
                    self.promote.execute()
                self.assertFalse(self.writes)
        for path, bad in [(Path("build/artifacts") / FILE, b"altered"),
                          (Path("build/artifacts") / (FILE + ".sha256"), b"bad"),
                          (Path("build/e2e-result.json"), b"{}")]:
            saved = path.read_bytes()
            path.write_bytes(bad)
            with self.subTest(path=str(path)), self.assertRaises(release.Refused):
                self.promote.execute()
            path.write_bytes(saved)
            self.assertFalse(self.writes)

    def test_coordinated_inventory_drift(self):
        self.meta["inventorySha256"] = "b" * 64
        self.evidence = encode({**self.meta, "httpE2e": "passed"})
        self.write_workspace()
        self.logs[1]["data"] = base64.b64encode(self.http_line("b" * 64).encode()).decode()
        with self.assertRaisesRegex(release.Refused, "package and HTTP test disagree"):
            self.promote.execute()
        self.assertFalse(self.writes)
        self.packaged[0]["data"] = self.package_line("b" * 64)
        with self.assertRaisesRegex(release.Refused, "archive and HTTP inventory disagree"):
            self.promote.execute()
        self.assertFalse(self.writes)

    def test_legacy_and_conflicting_inventory_proofs(self):
        digest = self.meta["sha256"]
        for data in (f"AQK8_JVM_FILE={FILE} SHA256={digest}",
                     f"AQK8_JVM_FILE=wrong.tar.gz SHA256={digest} INVENTORY_SHA256={self.inventory}"):
            with patch.dict(self.packaged[0], {"data": base64.b64encode(data.encode()).decode()}):
                with self.assertRaisesRegex(release.Refused, "package and HTTP test disagree"):
                    self.promote.execute()
            self.assertFalse(self.writes)
        self.packaged.append(self.packaged[0].copy())
        with self.assertRaisesRegex(release.Refused, "package and HTTP test disagree"):
            self.promote.execute()
        self.assertFalse(self.writes)

    def test_real_log_record_types_and_null_payload(self):
        self.packaged.extend([dict(step_id=2, type=2, data=None),
                              dict(step_id=2, type=3, data=None),
                              dict(step_id=2, type=4, data=None),
                              dict(step_id=2, type=0, data=None)])
        self.logs.append(dict(step_id=4, type=2, data=None))
        self.promote.execute()
        self.assertEqual(len(self.writes), 3)

    def test_control_records_cannot_supply_proof(self):
        for kind in (2, 3, 4):
            with self.subTest(kind=kind), patch.dict(self.packaged[0], {"type": kind}):
                with self.assertRaisesRegex(release.Refused, "package and HTTP test disagree"):
                    self.promote.execute()
            self.assertFalse(self.writes)

    def test_invalid_log_record_fails_before_writing(self):
        for record in (dict(step_id=99, type=2, data=None),
                       dict(step_id=2, type=99, data=None),
                       dict(step_id=2, type=True, data=None),
                       dict(step_id=2, type=0, data=123),
                       dict(step_id=2, type=0),
                       dict(step_id=2, type=0, data="!invalid!"),
                       dict(step_id=2, type=1, data="/w==")):
            with self.subTest(record=record):
                self.packaged.append(record)
                try:
                    with self.assertRaises(release.Refused):
                        self.promote.execute()
                    self.assertFalse(self.writes)
                finally:
                    self.packaged.pop()

    def test_missing_proof_and_expiration(self):
        for attr in ("rules", "logs", "statuses", "packaged"):
            with self.subTest(attr=attr), patch.object(self, attr, []), self.assertRaises(release.Refused):
                self.promote.execute()
        with patch("time.time", return_value=self.now + release.WEEK), self.assertRaises(release.Refused):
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
        with patch("http.client.HTTPSConnection") as connection, patch.object(release, "LIMIT", 8), \
                patch.object(release, "RETRY_DELAYS", ()):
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

    def test_transient_retry_then_success_and_no_retry_on_client_error(self):
        with patch("http.client.HTTPSConnection") as connection, patch("time.sleep") as sleep:
            conn = connection.return_value
            ok = type("Resp", (), {"status": 200, "read": lambda self, _: b"ok"})()
            bad = type("Resp", (), {"status": 503, "read": lambda self, _: b""})()
            conn.getresponse.side_effect = [TimeoutError(), bad, ok]
            self.assertEqual(release.request(POLICY["gitea"], "/file"), b"ok")
            self.assertEqual(conn.getresponse.call_count, 3)
            self.assertEqual([c.args[0] for c in sleep.call_args_list], [1, 2])
            conn.getresponse.side_effect = [type("Resp", (), {"status": 403, "read": lambda self, _: b""})()]
            conn.getresponse.reset_mock()
            sleep.reset_mock()
            with self.assertRaises(release.Refused):
                release.request(POLICY["gitea"], "/file")
            self.assertEqual(conn.getresponse.call_count, 1)
            sleep.assert_not_called()

    def test_archive_inventory_rejects_invalid_entries(self):
        for names, kind in [(["quarkus-app/../escape"], tarfile.REGTYPE),
                            (["quarkus-app/runner.jar"] * 2, tarfile.REGTYPE),
                            (["quarkus-app/runner.jar"], tarfile.SYMTYPE),
                            (["quarkus-app/extra/runner.jar"], tarfile.REGTYPE),
                            (["quarkus-app/runner.jar"], tarfile.DIRTYPE)]:
            stream = io.BytesIO()
            with tarfile.open(fileobj=stream, mode="w:gz") as bundle:
                for name in names:
                    info = tarfile.TarInfo(name)
                    info.type = kind
                    if kind == tarfile.REGTYPE:
                        info.size = 1
                        bundle.addfile(info, io.BytesIO(b"x"))
                    else:
                        bundle.addfile(info)
            with self.subTest(names=names, kind=kind), self.assertRaises(release.Refused):
                release.archive_inventory(stream.getvalue())
        with self.assertRaises(release.Refused):
            release.archive_inventory(b"not a gzip tar")

    def test_untrusted_events_and_file_limit(self):
        for event in ("pull_request", "push", "manual", "deployment"):
            with self.assertRaises(release.Refused):
                release.Publisher(POLICY, event, 43, 0, SHA)
        with tempfile.TemporaryDirectory() as folder, patch.object(release, "LIMIT", 8):
            file = Path(folder) / "fixture"
            file.write_bytes(b"x" * 8)
            self.assertEqual(len(release.read_file(file)), 8)
            file.write_bytes(b"x" * 9)
            with self.assertRaises(release.Refused):
                release.read_file(file)


if __name__ == "__main__":
    unittest.main()
