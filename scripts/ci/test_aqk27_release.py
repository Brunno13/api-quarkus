"""Offline unit tests for AQK-27 Gotify notifications and Gitea/GitHub releases."""
from contextlib import redirect_stdout
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

import aqk27_notify_gotify as gotify
import aqk27_release_publish as rel


class FakeResponse:
    def __init__(self, status, body=b"{}"):
        self.status = status
        self._body = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")

    def read(self):
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False


class FakeOpener:
    def __init__(self, handler):
        self.handler = handler
        self.calls = []

    def open(self, req, timeout=None):
        self.calls.append((req.get_method(), req.full_url, dict(req.header_items()), req.data, timeout))
        status, body = self.handler(req)
        if status >= 400:
            raw = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")
            raise urllib.error.HTTPError(req.full_url, status, "err", {}, io.BytesIO(raw))
        return FakeResponse(status, body)


def setup_workspace(root, version="1.7.0"):
    (root / "template").mkdir(parents=True)
    (root / "template/identity.json").write_text(
        json.dumps({"serviceName": "api-quarkus", "imageName": "api-quarkus", "projectVersion": version}),
        encoding="utf-8",
    )
    art = root / "build/artifacts"
    art.mkdir(parents=True)
    archive_bytes = b"fake-jvm-tar-gz-bytes"
    archive_sha = hashlib.sha256(archive_bytes).hexdigest()
    base = f"api-quarkus-{version}-jvm"
    (art / f"{base}.tar.gz").write_bytes(archive_bytes)
    (art / f"{base}.tar.gz.sha256").write_text(f"{archive_sha}  {base}.tar.gz\n", encoding="utf-8")
    meta = {"sha256": archive_sha, "projectVersion": version}
    (art / f"{base}.json").write_text(json.dumps(meta), encoding="utf-8")
    (root / "build/e2e-result.json").write_text(json.dumps({**meta, "httpE2e": "passed"}), encoding="utf-8")

    jvm_digest = "sha256:" + "a" * 64
    native_digest = "sha256:" + "b" * 64
    for variant, digest in (("jvm", jvm_digest), ("native", native_digest)):
        d = root / "build/oci" / variant
        d.mkdir(parents=True)
        (d / "index.json").write_text(json.dumps({"manifests": [{"digest": digest}]}), encoding="utf-8")
    return archive_sha, jvm_digest, native_digest


class GotifyTest(unittest.TestCase):
    def test_exact_trigger_phrases_header_auth_and_priorities(self):
        fixed_now = datetime(2026, 12, 25, 15, 30, tzinfo=timezone.utc)  # 12:30 UTC-3
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            setup_workspace(root)
            env = {
                "CI_PIPELINE_EVENT": "tag",
                "CI_COMMIT_REF": "refs/tags/v1.7.0",
                "GOTIFY_TOKEN": "secret-gotify-tok",
            }
            expected = {
                "start": ("WoodpeckerCI · Api-quarkus · Production pipeline started · 25/12/2026 12:30", 5),
                "success": (
                    "WoodpeckerCI · Api-quarkus · Production pipeline finished successfully · 25/12/2026 12:30",
                    5,
                ),
                "failure": ("WoodpeckerCI · Api-quarkus · Production pipeline failed · 25/12/2026 12:30", 8),
            }
            for stage, (msg, prio) in expected.items():
                opener = FakeOpener(lambda _req: (200, {"id": 1}))
                out = io.StringIO()
                with redirect_stdout(out):
                    rc = gotify.send_notification(stage, env=env, root=root, opener=opener, now=fixed_now)
                self.assertEqual(rc, 0)
                self.assertIn(f"AQK27_GOTIFY=SENT stage={stage}", out.getvalue())
                self.assertNotIn("secret-gotify-tok", out.getvalue())
                method, url, headers, data, _ = opener.calls[0]
                self.assertEqual(method, "POST")
                self.assertNotIn("token=", url)
                self.assertEqual(headers.get("X-gotify-key"), "secret-gotify-tok")
                body = json.loads(data.decode("utf-8"))
                self.assertEqual(body, {"title": "WoodpeckerCI", "message": msg, "priority": prio})

    def test_skips_outside_tag_or_when_unconfigured_and_is_best_effort_on_error(self):
        out = io.StringIO()
        with redirect_stdout(out):
            self.assertEqual(gotify.send_notification("start", env={"CI_PIPELINE_EVENT": "push"}), 0)
        self.assertIn("SKIP (context)", out.getvalue())

        out = io.StringIO()
        with redirect_stdout(out):
            self.assertEqual(
                gotify.send_notification(
                    "start",
                    env={"CI_PIPELINE_EVENT": "tag", "CI_COMMIT_REF": "refs/tags/v1.7.0"},
                ),
                0,
            )
        self.assertIn("SKIP (unconfigured)", out.getvalue())

        opener = FakeOpener(lambda _req: (502, b"secret-gotify-tok"))
        out = io.StringIO()
        with redirect_stdout(out):
            rc = gotify.send_notification(
                "failure",
                env={
                    "CI_PIPELINE_EVENT": "tag",
                    "CI_COMMIT_REF": "refs/tags/v1.7.0",
                    "GOTIFY_TOKEN": "secret-gotify-tok",
                },
                opener=opener,
            )
        self.assertEqual(rc, 0)
        self.assertIn("WARN status=502", out.getvalue())
        self.assertNotIn("secret-gotify-tok", out.getvalue())


class ReleasePublishTest(unittest.TestCase):
    def setUp(self):
        self.base_env = {
            "CI_PIPELINE_EVENT": "tag",
            "CI_COMMIT_REF": "refs/tags/v1.7.0",
            "CI_COMMIT_SHA": "c" * 40,
            "CI_FORGE_URL": "https://forge.example.invalid",
            "CI_REPO_OWNER": "demo",
            "CI_REPO_NAME": "api-quarkus",
        }

    def test_gitea_release_handles_null_assets_updates_idempotently_and_attaches_e2e_json(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            archive_sha, jvm_digest, native_digest = setup_workspace(root)
            state = {"exists": False, "first_list": True, "transient_post": True}
            uploaded_json = {}

            def handler(req):
                m, u = req.get_method(), req.full_url
                if m == "GET" and u.endswith("/releases/tags/v1.7.0"):
                    return (200, {"id": 42}) if state["exists"] else (404, {})
                if m == "POST" and u.endswith("/releases"):
                    if state["transient_post"]:
                        state["transient_post"] = False
                        return 503, b"temporary"
                    state["exists"] = True
                    body = json.loads(req.data.decode("utf-8"))
                    self.assertIn(archive_sha, body["body"])
                    self.assertIn(jvm_digest, body["body"])
                    self.assertIn(native_digest, body["body"])
                    self.assertIn("forge.example.invalid/demo/api-quarkus-native@", body["body"])
                    return 201, {"id": 42}
                if m == "PATCH" and u.endswith("/releases/42"):
                    return 200, {"id": 42}
                if m == "GET" and u.endswith("/releases/42/assets"):
                    if state["first_list"]:
                        state["first_list"] = False
                        return 200, b"null"  # Go nil slice from Gitea API
                    return 200, [{"id": 99, "name": "api-quarkus-1.7.0-jvm.tar.gz"}]
                if m == "DELETE" and u.endswith("/releases/42/assets/99"):
                    return 204, b""
                if m == "POST" and "/releases/42/assets?name=" in u:
                    name = u.split("name=")[1]
                    if name.endswith(".json"):
                        uploaded_json["raw"] = req.data
                    return 201, {"id": 100, "name": name}
                raise AssertionError(f"Unexpected call {m} {u}")

            opener = FakeOpener(handler)
            env = {**self.base_env, "GITEA_TOKEN": "secret-gitea-tok"}
            with patch.object(rel, "build_changelog", return_value=("v1.6.0", "- abc1234 feat")), \
                 patch.object(rel.time, "sleep"):
                out = io.StringIO()
                with redirect_stdout(out):
                    self.assertEqual(rel.publish_gitea_release(env, root=root, opener=opener), 0)
                self.assertIn("AQK27_GITEA_RELEASE=PASS tag=v1.7.0 id=42 assets=3", out.getvalue())
                self.assertNotIn("secret-gitea-tok", out.getvalue())
                self.assertIn(b'"httpE2e": "passed"', uploaded_json["raw"])

                # Second run updates existing release and replaces existing asset idempotently.
                out2 = io.StringIO()
                with redirect_stdout(out2):
                    self.assertEqual(rel.publish_gitea_release(env, root=root, opener=opener), 0)
                methods = [c[0] for c in opener.calls]
                self.assertIn("PATCH", methods)
                self.assertIn("DELETE", methods)

    def test_github_release_omits_private_hostname_derived_from_repo_url_and_uploads_e2e_json(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            archive_sha, jvm_digest, native_digest = setup_workspace(root)
            captured = {}

            def handler(req):
                m, u = req.get_method(), req.full_url
                if m == "GET" and u.endswith("/releases/tags/v1.7.0"):
                    return 404, {}
                if m == "POST" and u.endswith("/releases"):
                    captured["body"] = json.loads(req.data.decode("utf-8"))["body"]
                    return 201, {"id": 77}
                if m == "GET" and u.endswith("/releases/77/assets"):
                    return 200, []
                if m == "POST" and "uploads.github.com" in u:
                    name = u.split("name=")[1]
                    if name.endswith(".json"):
                        captured["json"] = json.loads(req.data.decode("utf-8"))
                    return 201, {"id": 200, "name": name}
                raise AssertionError(f"Unexpected call {m} {u}")

            opener = FakeOpener(handler)
            env = {
                "CI_PIPELINE_EVENT": "tag",
                "CI_COMMIT_REF": "refs/tags/v1.7.0",
                "CI_COMMIT_SHA": "c" * 40,
                "CI_REPO_URL": "https://forge.example.invalid/demo/api-quarkus",
                "GITHUB_TOKEN": "secret-gh-tok",
                "GITHUB_REPO": "DemoOrg/api-quarkus",
            }
            with patch.object(rel, "build_changelog", return_value=("v1.6.0", "- abc1234 feat")):
                out = io.StringIO()
                with redirect_stdout(out):
                    self.assertEqual(rel.publish_github_release(env, root=root, opener=opener), 0)
                self.assertIn("AQK27_GITHUB_RELEASE=PASS", out.getvalue())
                self.assertNotIn("secret-gh-tok", out.getvalue())

            body = captured["body"]
            self.assertIn(archive_sha, body)
            self.assertIn(jvm_digest, body)
            self.assertIn(native_digest, body)
            self.assertNotIn("forge.example.invalid", body)
            self.assertEqual(captured["json"]["httpE2e"], "passed")

    def test_github_mirror_unshallows_uses_env_auth_without_argv_leak_and_fallbacks_tag_ref(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            setup_workspace(root)
            out = io.StringIO()
            with redirect_stdout(out):
                self.assertEqual(rel.mirror_to_github(self.base_env, root=root), 0)
            self.assertIn("SKIP (unconfigured)", out.getvalue())

            calls = []

            def fake_git(r, *args, extra_env=None, timeout=120):
                calls.append((args, extra_env))

                class Done:
                    def __init__(self, rc=0, stdout=""):
                        self.returncode = rc
                        self.stdout = stdout
                        self.stderr = ""

                if args == ("rev-parse", "--is-shallow-repository"):
                    return Done(0, "true\n")
                if args[:3] == ("rev-parse", "--verify", "--quiet"):
                    return Done(1, "")
                return Done(0, "")

            env = {**self.base_env, "GITHUB_TOKEN": "secret-gh-tok", "GITHUB_REPO": "DemoOrg/api-quarkus"}
            with patch.object(rel, "git_run", side_effect=fake_git):
                out2 = io.StringIO()
                with redirect_stdout(out2):
                    self.assertEqual(rel.mirror_to_github(env, root=root), 0)

            args_list = [c[0] for c in calls]
            self.assertIn(("fetch", "--unshallow", "--tags", "--quiet"), args_list)
            push_calls = [(a, e) for a, e in calls if a[0] == "push"]
            self.assertEqual(len(push_calls), 2)
            for args, extra_env in push_calls:
                self.assertNotIn("--force", args)
                self.assertNotIn("secret-gh-tok", " ".join(args))
                self.assertEqual(extra_env["GIT_CONFIG_COUNT"], "1")
                self.assertEqual(extra_env["GIT_CONFIG_KEY_0"], "http.https://github.com/.extraheader")
                self.assertTrue(extra_env["GIT_CONFIG_VALUE_0"].startswith("Authorization: Basic "))
            self.assertEqual(push_calls[0][0], ("push", "https://github.com/DemoOrg/api-quarkus.git", "HEAD:refs/heads/main"))
            self.assertEqual(
                push_calls[1][0],
                ("push", "https://github.com/DemoOrg/api-quarkus.git", "HEAD:refs/tags/v1.7.0"),
            )

    def test_refuses_non_tag_event_and_unsafe_multipart_filename(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            setup_workspace(root)
            with self.assertRaises(rel.ReleaseError):
                rel.publish_gitea_release({"CI_PIPELINE_EVENT": "push"}, root=root)
        with self.assertRaises(rel.ReleaseError):
            rel.multipart_file("attachment", 'bad"\r\nname.txt', b"x")


if __name__ == "__main__":
    unittest.main()
