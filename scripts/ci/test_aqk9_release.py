"""Offline direct tag release and OCI transport tests. No real daemon or credentials."""
import base64
from contextlib import chdir, nullcontext, redirect_stdout
from importlib import import_module
from io import StringIO
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import aqk8_release as release
import aqk9_build as worker
import aqk9_oci as oci
import aqk9_release as combined
from aqk9_registry import Registry
import test_aqk8_release as legacy

POLICY = {**legacy.POLICY, "image": "catalog"}
encode = legacy.encode


def descriptor(media, raw):
    return dict(mediaType=media, digest=oci.digest(raw), size=len(raw))


def fixture(variant, payload):
    root = Path("build/oci") / variant
    blobs = root / "blobs/sha256"
    blobs.mkdir(parents=True)
    meta = oci.labels(variant, POLICY["image"], "demo", legacy.VERSION, legacy.SHA, 43, 0, payload)
    layer = b"fixture layer " + variant.encode()
    config = encode(dict(architecture="arm64", os="linux", config=dict(User=oci.USERS[variant], Labels=meta),
                         rootfs=dict(type="layers", diff_ids=[oci.digest(layer)])))
    raw = encode(dict(schemaVersion=2, mediaType=oci.MANIFEST, config=descriptor(oci.CONFIG, config),
                      layers=[descriptor(oci.LAYER, layer)]))
    for data in (config, layer, raw):
        (blobs / oci.digest(data)[7:]).write_bytes(data)
    (root / "oci-layout").write_bytes(encode(dict(imageLayoutVersion="1.0.0")))
    (root / "index.json").write_bytes(encode(dict(schemaVersion=2, manifests=[descriptor(oci.MANIFEST, raw)])))
    return oci.Layout(variant)


class Joint(unittest.TestCase):
    def setUp(self):
        f = self.f = legacy.ReleaseTest()
        self.addCleanup(f.doCleanups)
        f.setUp()
        f.store.clear()
        f.identity["imageName"] = POLICY["image"]
        self.oci = {}
        self.oci_tags = {"jvm": ["0.9.0"], "native": ["0.9.0"]}
        self.oci_name_unknown = False
        self.uploads = []
        self.stop_at = self.redirect = self.corrupt = None
        self.step = dict(id=6, name="build-oci-arm64", state="success", started=f.now - 295, finished=f.now - 200)
        f.build["children"].insert(4, self.step)
        self.logs = {6: []}
        self.layouts = {}
        for variant, payload in [("jvm", f.inventory), ("native", "2" * 64)]:
            image = self.layouts[variant] = fixture(variant, payload)
            self.line(6, "AQK9_IMAGE=" + image.image_id)
            self.line(6, "AQK9_PASS=" + variant)
            self.line(6, f"AQK9_OCI=PASS VARIANT={variant} MANIFEST={image.digest} "
                         f"CONFIG={image.image_id} PAYLOAD={payload}")
        self.enterContext(patch.object(release, "request", side_effect=self.request))
        self.enterContext(patch.object(Registry, "exchange", autospec=True, side_effect=self.exchange))

    def line(self, step, text):
        self.logs[step].append(dict(step_id=step, type=0, data=base64.b64encode(text.encode()).decode()))

    def request(self, origin, path, **kwargs):
        for i in self.logs:
            if path == f"/api/repos/8/logs/43/{i}":
                self.assertEqual(origin, POLICY["woodpecker"])
                return encode(self.logs[i])
        return self.f.request(origin, path, **kwargs)

    def exchange(self, registry, method, path, headers, body, limit):
        self.assertEqual(registry.origin, POLICY["gitea"])
        if path.startswith("/v2/token?"):
            write = path.endswith("%2Cpush")
            self.assertEqual(write, "Authorization" in headers)
            return 200, {}, encode(dict(token="write" if write else "read"))
        self.assertTrue(path.startswith(registry.root))
        self.assertEqual(headers["Authorization"], "Bearer " + ("read" if method in ("GET", "HEAD") else "write"))
        if method == "GET" and path.endswith("/tags/list?n=1000"):
            if self.oci_name_unknown:
                return 404, {}, encode(dict(errors=[dict(code="NAME_UNKNOWN")]))
            variant = registry.name.rsplit("-", 1)[1]
            return 200, {}, encode(dict(name=f"{registry.owner}/{registry.name}", tags=self.oci_tags[variant]))
        if method in ("GET", "HEAD"):
            if path not in self.oci:
                return 404, {}, encode(dict(errors=[dict(code="MANIFEST_UNKNOWN")]))
            data = self.oci[path]
            return 200, {"Content-Type": oci.MANIFEST, "Docker-Content-Digest": oci.digest(data)}, data
        if method == "POST":
            self.assertTrue(path.endswith("/blobs/uploads/"))
            return 202, {"Location": self.redirect or registry.origin + path + "session-1"}, b""
        self.assertEqual(method, "PUT")
        if path == self.stop_at:
            raise TimeoutError()
        if "?digest=" in path:
            self.assertTrue(path.endswith("?digest=" + oci.digest(body)))
            path = registry.root + "blobs/" + oci.digest(body)
        else:
            self.assertEqual(headers["Content-Type"], oci.MANIFEST)
            self.oci[registry.root + "manifests/" + oci.digest(body)] = body
            variant = registry.name.rsplit("-", 1)[1]
            tag = path.rsplit("/", 1)[1]
            if tag not in self.oci_tags[variant]:
                self.oci_tags[variant].append(tag)
        self.assertNotIn(path, self.oci)
        self.uploads.append(path)
        self.oci[path] = b"drift" if self.corrupt == path else body
        return 201, {}, b""

    def execute(self, policy=POLICY):
        publisher = release.Publisher(policy, "tag", 43, 0, legacy.SHA, combined.Images(policy))
        publisher.execute()

    def path(self, variant, tag=legacy.VERSION):
        return f"/v2/org/catalog-{variant}/manifests/{tag}"

    def test_both_variants_and_jvm_package_publish_with_portainer_output(self):
        lines = []
        with patch("builtins.print", side_effect=lambda *args, **kwargs: lines.append(" ".join(map(str, args)))):
            self.execute()
        text = "\n".join(lines)
        native_digest = self.layouts["native"].digest
        jvm_digest = self.layouts["jvm"].digest
        self.assertIn(f"image: forge.invalid/org/catalog-native@{native_digest}", text)
        self.assertIn(f"# JVM alternative: image: forge.invalid/org/catalog-jvm@{jvm_digest}", text)
        self.assertIn(f"# Generic JVM SHA256: {self.f.meta['sha256']}", text)
        self.assertIn(f"AQK9_PUBLISHED=jvm MANIFEST={jvm_digest}", text)
        self.assertIn(f"AQK9_PUBLISHED=native MANIFEST={native_digest}", text)
        self.assertIn(f"AQK8_PACKAGES=PASS EVENT=tag PRODUCER=43.0 SHA256={self.f.meta['sha256']}", text)
        # Idempotent rerun succeeds without duplicate uploads.
        self.execute()
        for v, layout in self.layouts.items():
            for tag in (legacy.VERSION, layout.digest):
                self.assertEqual(self.oci[self.path(v, tag)], layout.manifest)
        self.assertEqual(len(self.uploads), 6)
        self.assertEqual(len(self.f.writes), 3)

    def test_first_release_handles_unknown_oci_repository(self):
        self.oci_name_unknown = True
        self.execute()
        self.assertEqual(len(self.uploads), 6)
        self.assertEqual(len(self.f.writes), 3)

    def test_failed_variant_rejected_then_restored(self):
        for variant in oci.USERS:
            with self.subTest(variant=variant):
                self.line(6, "AQK9_FAILED=" + variant)
                with self.assertRaises(release.Refused):
                    self.execute()
                self.logs[6].pop()
                self.assertFalse(self.uploads or self.f.writes)
                layout = self.layouts[variant]
                blob = layout.root / "blobs/sha256" / layout.items[1]["digest"][7:]
                original = blob.read_bytes()
                blob.write_bytes(original[::-1])
                with self.assertRaises(ValueError):
                    self.execute()
                self.assertFalse(self.uploads or self.f.writes)
                blob.write_bytes(original)
        self.execute()
        self.assertEqual(len(self.uploads), 6)

    def test_refuse_conflicts_before_any_write(self):
        for v in oci.USERS:
            self.oci[self.path(v)] = b"conflict"
            with self.assertRaises(release.Refused):
                self.execute()
            del self.oci[self.path(v)]
        self.f.store[legacy.FINAL + legacy.FILE] = b"conflict"
        with self.assertRaises(release.Refused):
            self.execute()
        self.assertFalse(self.uploads or self.f.writes)

    def test_resume_partial_without_overwrite(self):
        self.stop_at = self.path("native")
        with patch("time.sleep"), self.assertRaises(TimeoutError):
            self.execute()
        self.assertIn(self.path("jvm"), self.oci)
        self.assertNotIn(self.path("native"), self.oci)
        self.assertFalse(self.f.writes)
        self.stop_at = None
        self.execute()
        self.assertEqual(self.uploads.count(self.path("jvm")), 1)
        self.assertEqual(self.uploads.count(self.path("native")), 1)
        self.assertEqual(len(self.f.writes), 3)

    def test_dynamic_version_floor_rejects_downgrade_in_git_or_oci(self):
        self.f.tags.append(dict(name="v1.1.0"))
        with self.assertRaisesRegex(release.Refused, "downgraded or reserved"):
            self.execute()
        self.f.tags.pop()
        for variant in oci.USERS:
            self.oci_tags[variant].append("1.2.0")
            with self.subTest(variant=variant), self.assertRaisesRegex(release.Refused, "downgraded or reserved"):
                self.execute()
            self.oci_tags[variant].pop()
        self.assertFalse(self.uploads or self.f.writes)

    def test_proof_and_identity_must_match(self):
        for obj, key, value in [(self.step, "state", "failure"), (self.step, "started", 1),
                                (self.f.identity, "imageName", "other"), (self.logs[6][1], "type", 2),
                                (self.logs[6][0], "data", self.logs[6][2]["data"]),
                                (self.logs[6][1], "step_id", 2)]:
            with patch.dict(obj, {key: value}), self.assertRaises(release.Refused):
                self.execute()
        self.logs[6].append(self.logs[6][2])
        with self.assertRaises(release.Refused):
            self.execute()
        self.assertFalse(self.uploads or self.f.writes)

    def test_readback_drift_fails_before_generic_upload(self):
        self.corrupt = self.path("jvm")
        with self.assertRaises(ValueError):
            self.execute()
        self.assertFalse(self.f.writes)

    def test_cross_origin_or_wrong_upload_session_refused(self):
        for bad in ("https://wrong.invalid/upload", "/v2/org/other/blobs/uploads/id",
                    "//wrong.invalid/upload", "/v2/org/catalog-jvm/blobs/uploads/../id"):
            self.redirect = bad
            with self.assertRaises(ValueError):
                self.execute()
        self.assertFalse(self.uploads or self.f.writes)


class Contracts(unittest.TestCase):
    def test_compiler_cleanup_on_success_error_and_interrupt(self):
        cid = b"c" * 64
        for error in (None, TimeoutError(), InterruptedError()):
            with self.subTest(error=error), patch.object(worker, "run", side_effect=[b"", cid, cid, cid, b"", b""]) as call:
                try:
                    with worker.owned_container("fixture") as owned:
                        self.assertEqual(owned, cid.decode())
                        if error:
                            raise error
                except (TimeoutError, InterruptedError) as exc:
                    self.assertIs(exc, error)
                self.assertEqual(call.call_args_list[4].args[-3:], ("rm", "-fv", cid.decode()))
                self.assertIn("label=aqk9.build=", call.call_args_list[-1].args[-1])
        with patch.object(worker, "run", side_effect=[b"", cid, cid, b"d" * 64]) as call:
            with self.assertRaises(ValueError), worker.owned_container("fixture"):
                pass
            self.assertFalse(any("rm" in c.args for c in call.call_args_list))

    def test_preflight_rejects_mismatched_mounts_before_compilation(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            workspace, private = base / "sources", base / "memory"
            workspace.mkdir()
            private.mkdir()

            def runtime(*args, **kwargs):
                if args[0] == "findmnt":
                    return fs
                if "inspect" in args and args[-1] == worker.MANDREL:
                    # A multi-platform index can lack OS and architecture at the top level.
                    return platform if "--platform=linux/arm64" in args else b"/"
                if "start" in args:
                    marker = next(workspace.iterdir()) / "probe"
                    target = next(private.iterdir()) / "probe"
                    target.write_bytes(marker.read_bytes() if shared else b"unrelated")
                return platform

            with patch.object(worker, "run", side_effect=runtime), redirect_stdout(StringIO()), \
                    patch.object(worker, "owned_container", side_effect=lambda *args: nullcontext("test")):
                for fs, platform, shared in [(b"ext4", b"linux/arm64", True), (b"tmpfs", b"linux/amd64", True),
                                             (b"tmpfs", b"linux/arm64", False)]:
                    with self.assertRaises(ValueError):
                        worker.preflight(workspace, private, 1000, 1000)
                shared = True
                worker.preflight(workspace, private, 1000, 1000)
            self.assertFalse(list(workspace.iterdir()) or list(private.iterdir()))

    def test_worker_failure_blocks_the_summary_until_restored(self):
        summary = import_module("aqk5-quality-summary")
        identity = dict(imageName="catalog", serviceName="demo", projectVersion=legacy.VERSION)
        source = dict(commitSha=legacy.SHA, pipelineNumber=43, pipelineReruns=0)
        for variant in oci.USERS:
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as tmp, chdir(tmp):
                image = fixture(variant, "2" * 64)
                worker.APP.mkdir()
                docker = Path("src/main/docker")
                docker.mkdir(parents=True)
                name = "native-arm64" if variant == "native" else "jvm"
                (docker / ("Dockerfile." + name)).write_text("FROM demo@" + oci.BASES[variant])
                binary = Path("runner")
                binary.write_bytes(b"fixture")
                for success in (True, False, True):
                    output = StringIO()
                    with patch.object(worker, "run", return_value=image.image_id.encode()), \
                            patch.object(worker, "loaded_image", return_value=nullcontext(image.image_id)), \
                            patch.object(worker.jvm, "digest", return_value="2" * 64), \
                            patch.object(worker, "verify_files") as verify, redirect_stdout(output), \
                            patch.object(worker.Lab, "execute") as execute:
                        if not success:
                            execute.side_effect = subprocess.CalledProcessError(1, "probe")
                        try:
                            worker.build(variant, identity, source, {}, binary, "2" * 64)
                            state = "success"
                        except subprocess.CalledProcessError:
                            state = "failure"
                        verify.assert_called_once()
                        execute.assert_called_once()
                    self.assertEqual("AQK9_OCI=PASS" in output.getvalue(), success)
                    statuses = {"ci/woodpecker/push/" + gate: {"status": "success"} for gate in summary.GATES}
                    statuses["ci/woodpecker/push/build-jvm"]["status"] = state
                    self.assertEqual(summary.summarize(statuses, "push")[0], success)

    def test_never_remove_foreign_image_and_clean_interrupted_load(self):
        from types import SimpleNamespace
        layout = SimpleNamespace(image_id="sha256:" + "1" * 64, digest="sha256:" + "2" * 64)
        tag = "aqk-lab-jvm:test"
        own = layout.image_id.encode()
        for responses in ([own], [b"", b"", own, own, b"unrelated"]):
            with patch.object(worker, "run", side_effect=responses) as cmd:
                with self.assertRaises(ValueError), worker.loaded_image(tag, "archive", layout):
                    pass
                self.assertFalse(any("rm" in c.args for c in cmd.call_args_list))
        with patch.object(worker, "run", side_effect=[b"", b"", own, own, own, b"", b""]) as cmd:
            with self.assertRaises(InterruptedError), worker.loaded_image(tag, "archive", layout):
                raise InterruptedError()
            self.assertEqual(cmd.call_args_list[-2].args[-3:], ("rm", "--no-prune", tag))

    def test_platform_user_and_descriptors(self):
        obj = dict(architecture="arm64", os="linux", config=dict(User="1001"),
                   rootfs=dict(type="layers", diff_ids=[oci.digest(b"layer")]))
        oci.configuration(encode(obj), "native", 1)
        for field, value in [("architecture", "amd64"), ("os", "windows"), ("config", {"User": "0"}),
                             ("variant", "v7"), ("rootfs", dict(type="layers", diff_ids=[]))]:
            with self.assertRaises(ValueError):
                oci.configuration(encode({**obj, field: value}), "native", 1)
        for key, value in [("digest", "../file"), ("size", True), ("urls", ["external"]), ("mediaType", "index")]:
            with self.assertRaises(ValueError):
                oci.descriptor({**descriptor(oci.MANIFEST, b"image"), key: value}, oci.MANIFEST)
        with self.assertRaises(ValueError):
            oci.document(b'{"key":1,"key":2}')

    def test_registry_errors_never_authorize_creation(self):
        client = Registry(POLICY["gitea"], "org", "demo-jvm", "fixture")
        for status in (301, 307, 401, 403, 404, 500, 200):
            with patch.object(client, "call", return_value=(status, {}, b"invalid")), self.assertRaises(ValueError):
                client.manifest("1.0.0", missing=True)
        for origin in ("http://forge.invalid", "https://forge.invalid/other", "https://user@forge.invalid"):
            with self.assertRaises(ValueError):
                Registry(origin, "org", "demo-jvm", "fixture")

    def test_registry_tags_handles_empty_null_and_rejects_bad_link(self):
        client = Registry(POLICY["gitea"], "org", "demo-jvm")
        with patch.object(client, "call", return_value=(404, {}, encode(dict(errors=[dict(code="NAME_UNKNOWN")])))):
            self.assertEqual(client.tags(), [])
        with patch.object(client, "call", return_value=(200, {}, encode(dict(name="org/demo-jvm", tags=None)))):
            self.assertEqual(client.tags(), [])
        with patch.object(client, "call", return_value=(
                200, {"Link": '<https://evil.invalid/v2/org/demo-jvm/tags/list?last=1>; rel="next"'},
                encode(dict(name="org/demo-jvm", tags=["1.0.0"])))), self.assertRaises(ValueError):
            client.tags()

    def test_registry_transient_retry_and_blob_session_restart(self):
        client = Registry(POLICY["gitea"], "org", "demo-jvm", "fixture")
        raw = b"blob-data"
        item = dict(digest=oci.digest(raw), size=len(raw))
        layout = type("L", (), {"blob": lambda self, i: raw})()
        with patch.object(client, "token", return_value="tok"), patch("time.sleep") as sleep, \
                patch.object(client, "exchange", side_effect=[
                    TimeoutError(),
                    (503, {}, b""),
                    (200, {}, b""),
                ]) as exchange:
            self.assertEqual(client.call("HEAD", "blobs/" + item["digest"])[0], 200)
            self.assertEqual(exchange.call_count, 3)
            self.assertEqual([c.args[0] for c in sleep.call_args_list], [1, 2])
        with patch.object(client, "token", return_value="tok"), patch("time.sleep"), \
                patch.object(client, "exchange", side_effect=[
                    (404, {}, b""),
                    (202, {"Location": "/v2/org/demo-jvm/blobs/uploads/s1"}, b""),
                    TimeoutError(),
                    (404, {}, b""),
                    (202, {"Location": "/v2/org/demo-jvm/blobs/uploads/s2"}, b""),
                    (201, {}, b""),
                    (200, {}, raw),
                ]) as exchange:
            client.ensure_blob(item, layout, lambda: None)
            self.assertEqual(exchange.call_count, 7)
            self.assertIn("s2?digest=", exchange.call_args_list[5].args[1])
        with patch.object(client, "token", return_value="tok"), patch("time.sleep") as sleep, \
                patch.object(client, "exchange", return_value=(403, {}, b"")) as exchange:
            self.assertEqual(client.call("GET", "manifests/1.0.0")[0], 403)
            self.assertEqual(exchange.call_count, 1)
            sleep.assert_not_called()

    def test_workflow(self):
        workflow = Path(".woodpecker/build-jvm.yml").read_text()
        service_block = workflow.split("services:\n", 1)[1].split("\nsteps:", 1)[0]
        self.assertIn("event: push\n        branch: main", service_block)
        self.assertIn("event: tag\n        ref: refs/tags/v*", service_block)
        self.assertNotIn("pull_request", service_block)
        steps = {s.splitlines()[0]: s for s in workflow.split("\n  - name: ")[1:]}
        self.assertNotIn("retain-candidate", steps)
        for step in ("build-fast-jar", "verify-and-package"):
            self.assertIn("event: [pull_request, push]\n        branch: main", steps[step])
            self.assertIn("event: tag\n        ref: refs/tags/v*", steps[step])
        for step in ("prepare-http-e2e", "http-e2e-prod"):
            self.assertIn("event: push\n        branch: main", steps[step])
            self.assertIn("event: tag\n        ref: refs/tags/v*", steps[step])
            self.assertNotIn("pull_request", steps[step])
        for step in (
            "notify-start-release",
            "prepare-oci-workspace",
            "prepare-native-sources",
            "build-oci-arm64",
            "publish-release",
            "gitea-release",
            "github-mirror",
            "github-release",
            "notify-success-release",
            "notify-error-release",
        ):
            self.assertIn("event: tag\n        ref: refs/tags/v*", steps[step])
            self.assertNotIn("event: push", steps[step])
            self.assertNotIn("pull_request", steps[step])
        for step in ("prepare-oci-workspace", "prepare-native-sources", "build-oci-arm64"):
            self.assertNotIn("from_secret", steps[step])
        self.assertIn(worker.MANDREL, steps["prepare-native-sources"])
        self.assertEqual(steps["build-oci-arm64"].strip(), """build-oci-arm64
    image: aqk-oci-worker:2.20
    pull: false
    when:
      - event: tag
        ref: refs/tags/v*
    volumes:
      - /var/run/docker.sock:/var/run/docker.sock
      - /var/tmp/aqk-oci:/var/tmp/aqk-oci
      - /dev/shm/aqk-oci:/dev/shm/aqk-oci""")
        self.assertEqual(workflow.count("volumes:"), 1)
        self.assertEqual(workflow.count("docker.sock"), 2)
        self.assertEqual(
            [k for k, v in steps.items() if "from_secret:" in v],
            [
                "notify-start-release",
                "publish-release",
                "gitea-release",
                "github-mirror",
                "github-release",
                "notify-success-release",
                "notify-error-release",
            ],
        )
        self.assertNotIn("retain_write", steps["publish-release"])
        self.assertIn("release_write:", steps["publish-release"])
        self.assertIn("protection_read:", steps["publish-release"])
        for secret in ("gotify_token", "gitea_token", "github_token"):
            self.assertNotIn(secret, steps["publish-release"])
            self.assertNotIn(secret, steps["build-oci-arm64"])
        self.assertLess(workflow.index("name: build-oci-arm64"), workflow.index("name: publish-release"))
        self.assertLess(workflow.index("name: publish-release"), workflow.index("name: gitea-release"))
        self.assertLess(workflow.index("name: gitea-release"), workflow.index("name: github-mirror"))
        self.assertLess(workflow.index("name: github-mirror"), workflow.index("name: github-release"))
        self.assertEqual(len(list(Path(".woodpecker").glob("*.yml"))), 10)


if __name__ == "__main__":
    unittest.main()
