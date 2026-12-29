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
ENV = dict(CI_REPO="org/demo", CI_PIPELINE_EVENT="tag", CI_COMMIT_REF="refs/tags/v1.0.0",
           CI_PIPELINE_NUMBER="43", CI_PIPELINE_RERUNS="0", CI_COMMIT_SHA=SHA)


class WorkerTest(unittest.TestCase):
    def test_reject_context_or_credentials(self):
        worker.invocation(POLICY, ENV)
        for key, value in [("CI_PIPELINE_EVENT", "pull_request"), ("CI_PIPELINE_EVENT", "push"),
                           ("CI_COMMIT_REF", "refs/heads/main"), ("CI_COMMIT_REF", "refs/tags/v1.0.0-SNAPSHOT"),
                           ("CI_COMMIT_SHA", "bad"), ("CI_PIPELINE_NUMBER", "-1"), ("CI_PIPELINE_RERUNS", "01"),
                           ("CI_REPO", "org/other"), ("PLUGIN_RETAIN_WRITE", "fixture"),
                           ("PLUGIN_RELEASE_WRITE", "fixture"), ("PLUGIN_PROTECTION_READ", "fixture"),
                           ("PLUGIN_COMMAND", "fixture"), ("DOCKER_AUTH_CONFIG", "fixture")]:
            with self.subTest(key=key, value=value), self.assertRaises(release.Refused):
                worker.invocation(POLICY, {**ENV, key: value})

    def test_active_attempt_checked_against_ci(self):
        pub = worker.invocation(POLICY, ENV)
        pub.identity = Mock(return_value="1.0.0")
        pub.proof = Mock(return_value=("file", "inventory", "evidence"))
        pub.producer = Mock(return_value=dict(number=42))
        pub.check_version_floor = Mock()
        pub.forge = Mock(return_value=dict(name="v1.0.0", commit=dict(sha=SHA)))
        job = dict(name="build-oci-arm64", state="running")
        tasks = [job, dict(name="prepare-oci-workspace", state="success"),
                 dict(name="prepare-native-sources", state="success")]
        run = dict(event="tag", status="running", ref="refs/tags/v1.0.0", sender="maintainer",
                   commit=SHA, number=43, rerun_count=0,
                   workflows=[dict(name="build-jvm", state="running", children=tasks)])
        pub.woodpecker = Mock(return_value=run)
        self.assertEqual(worker.authorize(pub), ("1.0.0", "inventory", "evidence"))
        pub.woodpecker.assert_called_once_with("/pipelines/43")
        pub.forge.assert_called_once_with("/tags/v1.0.0")
        pub.producer.assert_called_once_with(run)
        pub.check_version_floor.assert_called_once_with("1.0.0")
        for obj, field, value in [(job, "state", "pending"), (run, "number", 41), (run, "rerun_count", 1),
                                  (run, "commit", "b" * 40), (run, "event", "push"),
                                  (run, "ref", "refs/tags/v1.0.1"), (run, "sender", "other"),
                                  (run, "status", "success")]:
            with patch.dict(obj, {field: value}), self.assertRaises(release.Refused):
                worker.authorize(pub)
        pub.forge.return_value = dict(name="v1.0.0", commit=dict(sha="b" * 40))
        with self.assertRaises(release.Refused):
            worker.authorize(pub)
        pub.forge.return_value = dict(name="v1.0.0", commit=dict(sha=SHA))
        pub.producer.side_effect = release.Refused("producer missing")
        with self.assertRaises(release.Refused):
            worker.authorize(pub)
        pub.producer.side_effect = None
        pub.check_version_floor.side_effect = release.Refused("downgraded or reserved stable version")
        with self.assertRaisesRegex(release.Refused, "downgraded or reserved"):
            worker.authorize(pub)

    def test_stage_uses_installed_helpers_and_rejects_drift(self):
        with tempfile.TemporaryDirectory() as folder:
            base = Path(folder).resolve()
            root = base / "checkout"

            def put(path, data):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)

            migrations = (
                "db/migrations/V001__users_email_unique.js",
                "db/migrations/V002__user_credentials.js",
                "db/migrations/V003__auth_sessions.js",
                "db/migrations/V004__auth_sessions_user_index.js",
            )
            for name in worker.TRUSTED_ASSETS:
                put(base / "assets" / name, b"reviewed")
                put(root / name, b"reviewed")
            for name in (*worker.ISOLATED_ASSETS, *migrations):
                put(root / name, b"isolated-v1")
            put(root / "scripts/ci/aqk9_build.py", b"untrusted")
            put(root / "build/e2e-result.json", b"proof")
            put(root / "template/identity.json", json.dumps(dict(
                serviceName="demo", imageName="demo", projectVersion="1.0.0")).encode())
            put(root / "src/main/resources/application.properties", b"fixture")
            put(root / "src/main/resources/i18n/seed_en.properties", b"error.common.internal=Failed\n")
            put(root / "src/main/resources/i18n/seed_pt_BR.properties", b"error.common.internal=Falha\n")
            for path in (worker.build.APP, worker.build.INPUT):
                put(root / path / "data", b"input")
            proof = ("1.0.0", "inventory", release.sha256(b"proof"))
            with patch.object(worker, "INSTALL", base):
                worker.stage(root, base / "approved", POLICY, proof)
                self.assertFalse((base / "approved/scripts/ci/aqk9_build.py").exists())
                for name in (*worker.ISOLATED_ASSETS, *migrations):
                    self.assertEqual((base / "approved" / name).read_bytes(), b"isolated-v1")
                self.assertEqual((base / "approved/scripts/ci").stat().st_mode & 0o777, 0o755)
                self.assertEqual((base / "approved/scripts/ci/AqkHttpE2e.java").stat().st_mode & 0o777, 0o644)
                self.assertEqual((base / "approved/build/e2e-app").stat().st_mode & 0o777, 0o755)
                self.assertEqual((base / "approved/build/e2e-app/data").stat().st_mode & 0o777, 0o644)

                # Drift in pinned Dockerfiles or E2E proof must still fail closed.
                for name in (*worker.TRUSTED_ASSETS, "build/e2e-result.json"):
                    saved = (root / name).read_bytes()
                    put(root / name, b"changed")
                    with self.subTest(name=name), self.assertRaises(release.Refused):
                        worker.stage(root, base / "rejected", POLICY, proof)
                    put(root / name, saved)

                # Adding a new versioned migration or updating an E2E probe from the
                # authorized tag commit works without rebuilding the worker image.
                put(root / "db/migrations/V005__future_index.js", b"future-migration")
                put(root / "scripts/ci/AqkHttpE2e.java", b"updated-probe")
                put(root / "src/main/resources/i18n/seed_es.properties", b"error.common.internal=Error\n")
                worker.stage(root, base / "evolved", POLICY, proof)
                self.assertEqual(
                    (base / "evolved/db/migrations/V005__future_index.js").read_bytes(),
                    b"future-migration",
                )
                self.assertEqual(
                    (base / "evolved/scripts/ci/AqkHttpE2e.java").read_bytes(),
                    b"updated-probe",
                )
                self.assertEqual(
                    (base / "evolved/src/main/resources/i18n/seed_es.properties").read_bytes(),
                    b"error.common.internal=Error\n",
                )

                # Symlinks and invalid migration names in isolated inputs are still refused.
                bad_link = root / "db/migrations/V006__linked.js"
                bad_link.symlink_to(root / "db/migrations/V001__users_email_unique.js")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "symlink-bad", POLICY, proof)
                bad_link.unlink()

                put(root / "db/migrations/Vbad.js", b"bad-name")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "name-bad", POLICY, proof)
                (root / "db/migrations/Vbad.js").unlink()

                put(root / "db/migrations/unexpected.js", b"unexpected")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "unexpected-bad", POLICY, proof)
                (root / "db/migrations/unexpected.js").unlink()

                put(root / "db/migrations/V007__gap.js", b"gap")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "gap-bad", POLICY, proof)
                (root / "db/migrations/V007__gap.js").unlink()

                bad_seed_link = root / "src/main/resources/i18n/seed_fr.properties"
                bad_seed_link.symlink_to(root / "src/main/resources/i18n/seed_en.properties")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "seed-link-bad", POLICY, proof)
                bad_seed_link.unlink()

                put(root / "src/main/resources/i18n/evil.properties", b"bad")
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "seed-name-bad", POLICY, proof)
                (root / "src/main/resources/i18n/evil.properties").unlink()

                saved_pt = (root / "src/main/resources/i18n/seed_pt_BR.properties").read_bytes()
                (root / "src/main/resources/i18n/seed_pt_BR.properties").unlink()
                with self.assertRaises(release.Refused):
                    worker.stage(root, base / "seed-missing-bad", POLICY, proof)
                put(root / "src/main/resources/i18n/seed_pt_BR.properties", saved_pt)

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
