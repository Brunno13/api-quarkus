"""Exercise the installed administrative worker without a Docker daemon."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import aqk8_release as release
import aqk9_worker as worker

SHA = "a" * 40
POLICY = dict(repository="org/demo", repoId=8, image="demo", service="demo", gitea="https://forge.invalid",
              woodpecker="https://ci.invalid", tagCreators=["maintainer"])
ENV = dict(CI_REPO="org/demo", CI_PIPELINE_EVENT="push", CI_COMMIT_BRANCH="main", CI_COMMIT_REF="refs/heads/main",
           CI_PIPELINE_NUMBER="42", CI_PIPELINE_RERUNS="1", CI_COMMIT_SHA=SHA)


class WorkerTest(unittest.TestCase):
    def test_reject_context_or_credentials(self):
        worker.invocation(POLICY, ENV)
        for key, value in [("CI_PIPELINE_EVENT", "pull_request"), ("CI_COMMIT_BRANCH", "feature"),
                           ("CI_COMMIT_REF", "refs/tags/v1.2.3"), ("CI_COMMIT_SHA", "bad"),
                           ("CI_PIPELINE_NUMBER", "-1"), ("CI_PIPELINE_RERUNS", "01"),
                           ("CI_REPO", "org/other"), ("PLUGIN_RETAIN_WRITE", "fixture"),
                           ("PLUGIN_RELEASE_WRITE", "fixture"), ("PLUGIN_COMMAND", "fixture"),
                           ("DOCKER_AUTH_CONFIG", "fixture")]:
            with self.subTest(key=key), self.assertRaises(release.Refused):
                worker.invocation(POLICY, {**ENV, key: value})

    def test_active_attempt_checked_against_ci(self):
        pub = worker.invocation(POLICY, ENV)
        pub.identity = Mock(return_value="1.0.0")
        pub.proof = Mock(return_value=("file", "inventory", "evidence"))
        job = dict(name="build-oci-arm64", state="running")
        tasks = [job, dict(name="prepare-oci-workspace", state="success"),
                 dict(name="prepare-native-sources", state="success")]
        run = dict(event="push", status="running", branch="main", ref="refs/heads/main", commit=SHA,
                   number=42, rerun_count=1, workflows=[dict(name="build-jvm", state="running", children=tasks)])
        pub.woodpecker = Mock(return_value=run)
        self.assertEqual(worker.authorize(pub), ("1.0.0", "inventory", "evidence"))
        pub.woodpecker.assert_called_once_with("/pipelines/42")
        for obj, field, value in [(job, "state", "pending"), (run, "number", 41), (run, "rerun_count", 0),
                                  (run, "commit", "b" * 40), (run, "event", "pull_request"),
                                  (run, "branch", "other"), (run, "ref", "refs/heads/other"),
                                  (run, "status", "success")]:
            with patch.dict(obj, {field: value}), self.assertRaises(release.Refused):
                worker.authorize(pub)

    def test_stage_uses_installed_helpers_and_rejects_drift(self):
        with tempfile.TemporaryDirectory() as folder:
            base = Path(folder).resolve()
            root = base / "checkout"

            def put(path, data):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)

            for name in worker.ASSETS:
                put(base / "assets" / name, b"reviewed")
                put(root / name, b"reviewed")
            put(root / "scripts/ci/aqk9_build.py", b"untrusted")
            put(root / "build/e2e-result.json", b"proof")
            put(root / "template/identity.json", json.dumps(dict(
                serviceName="demo", imageName="demo", projectVersion="1.0.0")).encode())
            put(root / "src/main/resources/application.properties", b"fixture")
            for path in (worker.build.APP, worker.build.INPUT):
                put(root / path / "data", b"input")
            proof = ("1.0.0", "inventory", release.sha256(b"proof"))
            with patch.object(worker, "INSTALL", base):
                worker.stage(root, base / "approved", POLICY, proof)
                self.assertFalse((base / "approved/scripts/ci/aqk9_build.py").exists())
                for name in (*worker.ASSETS, "build/e2e-result.json"):
                    saved = (root / name).read_bytes()
                    put(root / name, b"changed")
                    with self.subTest(name=name), self.assertRaises(release.Refused):
                        worker.stage(root, base / "rejected", POLICY, proof)
                    put(root / name, saved)
                worker.stage(root, base / "restored", POLICY, proof)

    def test_linked_workspace_file_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "source"
            source.mkdir()
            (source / "data").write_bytes(b"approved")
            worker.stage_tree(source, root / "ok")
            self.assertEqual((root / "ok/data").read_bytes(), b"approved")
            os.link(source / "data", source / "another")
            with self.assertRaises(release.Refused):
                worker.stage_tree(source, root / "bad")


if __name__ == "__main__":
    unittest.main()
