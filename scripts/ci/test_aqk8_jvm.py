"""Exercise the packaging gate against the fast-jar produced by this build."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import aqk8_jvm as jvm
import aqk8_release as release


class JvmPackageTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.identity = json.loads(Path("template/identity.json").read_bytes())
        cls.source = dict(commitSha="a" * 40, pipelineNumber=12, pipelineReruns=0, event="pull_request", dirty=False)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)
        self.output = self.work / "artifacts"

    def test_round_trip_and_corruption(self):
        manifest = jvm.package(jvm.APP, self.output, self.identity, self.source)
        self.assertFalse((self.work / "e2e-app").exists())
        self.assertEqual(json.loads(next(self.output.glob("*.json")).read_bytes()), manifest)
        archive = self.output / manifest["fileName"]
        checksum = jvm.digest(archive)
        self.assertEqual(manifest["sha256"], checksum)
        self.assertEqual(release.archive_inventory(archive.read_bytes()), manifest["inventorySha256"])
        self.assertEqual(next(self.output.glob("*.sha256")).read_text(), f"{checksum}  {archive.name}\n")
        self.assertEqual(manifest["projectVersion"], self.identity["projectVersion"])
        self.assertEqual(manifest["artifactType"], "jvm-fast-jar")
        for field, value in self.source.items():
            self.assertEqual(manifest[field], value)
        with self.assertRaisesRegex(jvm.InvalidCandidate, "already exists"):
            jvm.package(jvm.APP, self.output, self.identity, self.source)
        with archive.open("ab") as out:
            out.write(b"changed")
        with self.assertRaisesRegex(jvm.InvalidCandidate, "checksum"):
            jvm.verify_archive(archive, checksum, {})

    def test_push_and_tag_keep_verified_extraction_only_after_success(self):
        for event in ("push", "tag"):
            with self.subTest(event=event):
                sub = self.work / event
                sub.mkdir()
                out = sub / "artifacts"
                extracted = sub / "e2e-app"
                manifest = jvm.package(jvm.APP, out, self.identity, {**self.source, "event": event})
                self.assertEqual(jvm.inventory(extracted, self.identity), jvm.inventory(jvm.APP, self.identity))
                expected = manifest["inventorySha256"]
                self.assertEqual(jvm.inventory_digest(jvm.inventory(extracted, self.identity)), expected)
                self.assertEqual(len(list(out.iterdir())), 3)
                archive = out / manifest["fileName"]
                with self.assertRaisesRegex(jvm.InvalidCandidate, "already exists"):
                    jvm.verify_archive(archive, manifest["sha256"], jvm.inventory(jvm.APP, self.identity), extracted)
                bad = sub / "partial"
                with self.assertRaisesRegex(jvm.InvalidCandidate, "unexpected archive member"):
                    jvm.verify_archive(archive, manifest["sha256"], {}, bad)
                self.assertFalse(bad.exists())
                with (extracted / jvm.GENERATED).open("ab") as handle:
                    handle.write(b"changed after extraction")
                self.assertEqual(jvm.digest(archive), manifest["sha256"])
                self.assertNotEqual(jvm.inventory_digest(jvm.inventory(extracted, self.identity)), expected)

    def test_drift_and_unexpected_files(self):
        for key in ("serviceName", "projectVersion"):
            identity = {**self.identity, key: self.identity[key] + "-changed"}
            with self.assertRaisesRegex(jvm.InvalidCandidate, "identity"):
                jvm.package(jvm.APP, self.output, identity, self.source)
        tree = shutil.copytree(jvm.APP, self.work / "tree")
        for name in (".env", "quarkus/dump.hprof", "app/admin.jar", "reports.xml", "lib/main/unlisted.jar"):
            extra = tree / name
            extra.write_bytes(b"fixture")
            with self.assertRaisesRegex(jvm.InvalidCandidate, "unexpected"):
                jvm.package(tree, self.output, self.identity, self.source)
            extra.unlink()
        with ZipFile(next((tree / "app").glob("*.jar")), "a") as jar:
            jar.writestr("local.pem", "fixture")
        with self.assertRaisesRegex(jvm.InvalidCandidate, "resource"):
            jvm.package(tree, self.output, self.identity, self.source)
        self.assertFalse(self.output.exists())

    def test_partial_dependency_inventory(self):
        tree = shutil.copytree(jvm.APP, self.work / "tree")
        report = tree / jvm.DEPENDENCIES
        rows = report.read_text().splitlines()
        for row in rows:
            group, artifact, classifier, _, version = row.split(":")
            lib = tree / "lib/main" / f"{group}.{artifact}-{version}.jar"
            if not classifier and lib.is_file():
                break
        else:
            self.fail("No main dependency")
        lib.unlink()
        with self.assertRaisesRegex(jvm.InvalidCandidate, "missing"):
            jvm.package(tree, self.output, self.identity, self.source)
        rows.remove(row)
        report.write_text("\n".join(rows) + "\n")
        with self.assertRaisesRegex(jvm.InvalidCandidate, "classpath"):
            jvm.package(tree, self.output, self.identity, self.source)
        self.assertFalse(self.output.exists())

    def test_application_index_header(self):
        tree = shutil.copytree(jvm.APP, self.work / "tree")
        index = tree / jvm.INDEX
        original = index.read_bytes()
        for field, offset in (("magic", 0), ("version", 7), ("main", 10), ("classpath size", 42)):
            with self.subTest(field=field):
                changed = bytearray(original)
                changed[offset] ^= 1
                index.write_bytes(changed)
                with self.assertRaisesRegex(jvm.InvalidCandidate, "application index"):
                    jvm.expected_files(tree, self.identity)

    def test_checkout_and_event_guards(self):
        env = dict(CI_COMMIT_SHA="a" * 40, CI_COMMIT_BRANCH="main", CI_COMMIT_REF="refs/heads/main",
                   CI_PIPELINE_NUMBER="12", CI_PIPELINE_EVENT="pull_request", CI_PIPELINE_RERUNS="")
        with patch.dict("os.environ", {**env, "CI_PIPELINE_RERUNS": "2"}), \
                patch("subprocess.check_output", side_effect=["a" * 40, ""]):
            self.assertEqual(jvm.provenance()["pipelineReruns"], 2)
        for overrides, dirty in [({}, ""), ({"CI_PIPELINE_EVENT": "push"}, ""),
                                 ({"CI_PIPELINE_EVENT": "tag", "CI_COMMIT_BRANCH": "",
                                   "CI_COMMIT_REF": "refs/tags/v1.0.0"}, ""),
                                 ({"CI_PIPELINE_EVENT": "tag", "CI_COMMIT_BRANCH": "",
                                   "CI_COMMIT_REF": "refs/tags/v1.0.0-SNAPSHOT"}, ""),
                                 ({"CI_PIPELINE_EVENT": "tag", "CI_COMMIT_BRANCH": "",
                                   "CI_COMMIT_REF": "refs/heads/main"}, ""),
                                 ({"CI_COMMIT_SHA": "b" * 40}, ""),
                                 ({"CI_COMMIT_BRANCH": "other"}, ""), ({"CI_PIPELINE_NUMBER": ""}, ""),
                                 ({"CI_PIPELINE_RERUNS": "-1"}, ""), ({}, " M README.md")]:
            with patch.dict("os.environ", {**env, **overrides}), \
                    patch("subprocess.check_output", side_effect=["a" * 40, dirty]):
                ref = overrides.get("CI_COMMIT_REF", env["CI_COMMIT_REF"])
                event = overrides.get("CI_PIPELINE_EVENT", "pull_request")
                valid = (not dirty and overrides.get("CI_COMMIT_SHA", env["CI_COMMIT_SHA"]) == "a" * 40
                         and overrides.get("CI_PIPELINE_NUMBER", env["CI_PIPELINE_NUMBER"]) == "12"
                         and overrides.get("CI_PIPELINE_RERUNS", "") == ""
                         and ((event in ("pull_request", "push")
                               and overrides.get("CI_COMMIT_BRANCH", env["CI_COMMIT_BRANCH"]) == "main")
                              or (event == "tag" and ref == "refs/tags/v1.0.0")))
                if valid:
                    self.assertEqual(jvm.provenance(expected_version="1.0.0"), {**self.source, "event": event})
                else:
                    with self.assertRaises(jvm.InvalidCandidate):
                        jvm.provenance(expected_version="1.0.0")
        with patch.dict("os.environ", {**env, "CI_PIPELINE_EVENT": "tag", "CI_COMMIT_BRANCH": "",
                                       "CI_COMMIT_REF": "refs/tags/v2.0.0"}), \
                patch("subprocess.check_output", side_effect=["a" * 40, ""]), \
                self.assertRaisesRegex(jvm.InvalidCandidate, "version mismatch"):
            jvm.provenance(expected_version="1.0.0")


if __name__ == "__main__":
    unittest.main()
