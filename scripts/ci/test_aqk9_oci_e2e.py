"""Offline contracts for the supervised OCI laboratory. No Docker daemon is needed."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import aqk9_oci_e2e as oci


IMAGE = "sha256:" + "1" * 64
NETWORK = "2" * 64
CONTAINER = "3" * 64


class LabTest(unittest.TestCase):
    def setUp(self):
        self.lab = oci.Lab("native", IMAGE, Path("build/quarkus-app"), False)
        self.lab.docker = Mock()
        self.output = io.StringIO()
        self.enterContext(redirect_stdout(self.output))

    def test_sessions_migration_is_trusted_and_applied_on_both_passes(self):
        import aqk9_worker as worker
        migrations = [
            "V001__users_email_unique.js",
            "V002__user_credentials.js",
            "V003__auth_sessions.js",
            "V004__auth_sessions_user_index.js",
        ]
        for name in [*migrations, "auth_session_indexes.js"]:
            self.assertIn("db/migrations/" + name, worker.ASSETS)
        with patch.object(self.lab, "create", return_value=CONTAINER):
            self.lab.mongo()
        files = [c.args[-1] for c in self.lab.docker.call_args_list if "--file" in c.args]
        self.assertEqual(files, ["/check.js"] + (["/migrations/" + m for m in migrations] + ["/check.js"]) * 2)

    def test_rejects_tags_non_arm64_and_unexpected_user(self):
        for value in ("image:latest", "sha256:abc", IMAGE + "0"):
            with self.assertRaisesRegex(RuntimeError, "image_id"):
                oci.Lab("jvm", value, Path("."), False)
        for platform in ("linux/amd64:1001", "linux/arm64:0", "linux/arm64:185"):
            self.lab.docker.return_value = platform
            with self.assertRaisesRegex(RuntimeError, "platform_user"):
                self.lab.execute()
        self.assertTrue(all(c.args[0] == "image" for c in self.lab.docker.call_args_list))

    def test_distinct_runs_and_database_guard(self):
        other = oci.Lab("jvm", IMAGE, Path("."), True)
        self.assertNotEqual(self.lab.db, other.db)
        self.assertNotEqual(self.lab.label, other.label)
        for bad in ["", "admin", "api_quarkus_it_e2e_0", self.lab.db + "x", "api_quarkus_it_ci_1"]:
            with self.assertRaisesRegex(RuntimeError, "invalid_target"):
                oci.configuration("PRIMARY", bad)
        with self.assertRaisesRegex(RuntimeError, "invalid_target"):
            oci.configuration("UNKNOWN", self.lab.db)

    def test_rotation_and_fail_closed_settings(self):
        def env(mode):
            args = oci.configuration(mode, self.lab.db)
            result = dict(v.split("=", 1) for v in args[1::2])
            self.assertEqual(result["MONGODB_URI"], oci.URI)
            self.assertEqual(result["MONGODB_DATABASE"], self.lab.db)
            self.assertNotIn("APP_AUTH_RATE_LIMIT_HMAC_KEY_BASE64", result)
            return result
        self.assertNotIn("APP_AUTH_JWT_PRIVATE_KEY_PATH", env("MISSING"))
        self.assertNotIn("QUARKUS_CONFIG_LOCATIONS", env("NO_HMAC"))
        self.assertEqual(env("PRIMARY")["JWT_PUBLIC_KEY_LOCATION"], env("SWITCH")["JWT_SECONDARY_PUBLIC_KEY_LOCATION"])
        self.assertEqual(env("SWITCH")["JWT_PUBLIC_KEY_LOCATION"], env("RETIRED")["JWT_PUBLIC_KEY_LOCATION"])
        self.assertNotIn("JWT_SECONDARY_PUBLIC_KEY_LOCATION", env("RETIRED"))

    def test_network_guard_cleans_up_before_any_database_access(self):
        self.lab.docker.side_effect = ["linux/arm64:1001", IMAGE, "", NETWORK, "false"]
        with patch.object(self.lab, "cleanup") as cleanup, patch.object(self.lab, "mongo") as mongo:
            with self.assertRaisesRegex(RuntimeError, "isolation"):
                self.lab.execute()
            cleanup.assert_called_once()
            mongo.assert_not_called()

    def test_interrupted_create_recovers_only_own_resources(self):
        self.lab.docker.side_effect = ["", InterruptedError(), CONTAINER, CONTAINER, "", "", "", ""]
        with self.assertRaises(InterruptedError):
            self.lab.create("probe")
        self.lab.cleanup()
        self.lab.docker.assert_any_call("rm", "-fv", CONTAINER)
        self.assertIn("name=^/" + self.lab.network + "-probe$", self.lab.docker.call_args_list[2].args)
        self.lab.docker.reset_mock()
        self.lab.docker.side_effect = ["linux/arm64:1001", IMAGE, "", InterruptedError(), NETWORK,
                                       "", NETWORK, "", "", "", ""]
        with self.assertRaises(InterruptedError):
            self.lab.execute()
        self.lab.docker.assert_any_call("network", "rm", NETWORK)
        self.assertIn("label=" + self.lab.label, self.lab.docker.call_args_list[4].args)

    def test_cleanup_requires_exact_resource_ownership(self):
        self.lab.ids = [CONTAINER]
        self.lab.net_id = NETWORK
        self.lab.docker.side_effect = ["", "", "", "", ""]
        self.lab.cleanup()
        self.assertFalse(any("rm" in c.args for c in self.lab.docker.call_args_list))
        self.lab.docker.reset_mock()
        self.lab.docker.side_effect = [CONTAINER, "", NETWORK, "", "", "", ""]
        self.lab.cleanup()
        self.lab.docker.assert_any_call("rm", "-fv", CONTAINER)
        self.lab.docker.assert_any_call("network", "rm", NETWORK)
        self.assertIn("label=" + self.lab.label, self.lab.docker.call_args_list[0].args)

    def test_cleanup_rejects_residual_resources(self):
        self.lab.docker.return_value = "unexpected"
        with self.assertRaisesRegex(RuntimeError, "residual"):
            self.lab.cleanup()
        self.assertNotIn("CLEANUP_PASS", self.output.getvalue())

    def test_cleanup_continues_after_removal_failure(self):
        other = "4" * 64
        self.lab.ids = [other, CONTAINER]
        self.lab.net_id = NETWORK
        self.lab.docker.side_effect = [CONTAINER, RuntimeError("private detail"),
                                       other, "", NETWORK, "", CONTAINER, "", ""]
        with self.assertRaisesRegex(RuntimeError, "residual"):
            self.lab.cleanup()
        self.lab.docker.assert_any_call("rm", "-fv", other)
        self.lab.docker.assert_any_call("network", "rm", NETWORK)
        self.lab.docker.assert_any_call("volume", "ls", "-q", "--filter", "label=" + self.lab.label)
        self.assertNotIn("private detail", self.output.getvalue())
        self.assertNotIn("CLEANUP_PASS", self.output.getvalue())

    def test_cleanup_continues_after_query_failure_and_fails_closed(self):
        other = "4" * 64
        self.lab.ids = [other, CONTAINER]
        self.lab.net_id = NETWORK
        self.lab.docker.side_effect = [RuntimeError("ownership query failed"), other, "",
                                       NETWORK, RuntimeError("network removal failed"),
                                       RuntimeError("residual query failed"), "", ""]
        with self.assertRaisesRegex(RuntimeError, "cleanup_failed"):
            self.lab.cleanup()
        self.lab.docker.assert_any_call("rm", "-fv", other)
        self.lab.docker.assert_any_call("network", "rm", NETWORK)
        self.lab.docker.assert_any_call("volume", "ls", "-q", "--filter", "label=" + self.lab.label)
        self.lab.docker.assert_any_call("network", "ls", "-q", "--filter", "label=" + self.lab.label)
        self.assertFalse(any(c.args == ("rm", "-fv", CONTAINER) for c in self.lab.docker.call_args_list))
        self.assertIn("CLEANUP_ERRORS=3", self.output.getvalue())
        self.assertNotIn("CLEANUP_PASS", self.output.getvalue())

    def test_unexpected_probe_output_is_never_printed(self):
        probe = Mock(stdout=io.BytesIO(b"raw application output\nAQK9_untrusted details\n"))
        with self.assertRaisesRegex(RuntimeError, "unexpected_probe_event"):
            self.lab.receive(probe, "DONE")
        self.assertEqual("", self.output.getvalue())


if __name__ == "__main__":
    unittest.main()
