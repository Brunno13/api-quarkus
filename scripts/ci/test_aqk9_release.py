"""Offline joint retention, promotion and OCI transport tests. No real daemon or credentials."""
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

POLICY = {**legacy.POLICY, "image": "catalog", "lastStableVersion": "0.9.0"}
CANDIDATE = f"{legacy.SHA}.42.1"
ACCEPT = Path("acceptance.json")
encode = legacy.encode


def descriptor(media, raw):
    return dict(mediaType=media, digest=oci.digest(raw), size=len(raw))


def fixture(variant, payload):
    root = Path("build/oci") / variant
    blobs = root / "blobs/sha256"
    blobs.mkdir(parents=True)
    meta = oci.labels(variant, POLICY["image"], "demo", legacy.VERSION, legacy.SHA, 42, 1, payload)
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
        self.uploads = []
        self.stop_at = self.redirect = self.corrupt = None
        self.step = dict(id=6, name="build-oci-arm64", state="success", started=f.now - 295, finished=f.now - 200)
        f.build["children"].append(self.step)
        f.build["children"][4].update(started=f.now - 180, finished=f.now - 120)
        self.logs = {5: [], 6: []}
        self.layouts = {}
        for variant, payload in [("jvm", f.inventory), ("native", "2" * 64)]:
            image = self.layouts[variant] = fixture(variant, payload)
            self.line(6, "AQK9_IMAGE=" + image.image_id)
            self.line(6, "AQK9_PASS=" + variant)
            self.line(6, f"AQK9_OCI=PASS VARIANT={variant} MANIFEST={image.digest} "
                         f"CONFIG={image.image_id} PAYLOAD={payload}")
            self.line(5, f"AQK9_RETAINED={variant} MANIFEST={image.digest}")
        self.acceptance = dict(repository="org/demo", image="catalog", version=legacy.VERSION,
                               candidate=CANDIDATE, platform="linux/arm64", hardware="physical",
                               manifests={k: v.digest for k, v in self.layouts.items()},
                               acceptedBy="maintainer", acceptedAt=f.now - 85)
        ACCEPT.write_bytes(encode(self.acceptance))
        folder = Path("build/artifacts")
        folder.mkdir()
        for name, data in f.files.items():
            (folder / name).write_bytes(encode(f.meta) if name.endswith(".json") else data)
        Path("build/e2e-result.json").write_bytes(f.evidence)
        self.enterContext(patch.object(release, "request", side_effect=self.request))
        self.enterContext(patch.object(Registry, "exchange", autospec=True, side_effect=self.exchange))

    def line(self, step, text):
        self.logs[step].append(dict(step_id=step, type=0, data=base64.b64encode(text.encode()).decode()))

    def request(self, origin, path, **kwargs):
        for i in self.logs:
            if path == f"/api/repos/8/logs/42/{i}":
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
        self.assertNotIn(path, self.oci)
        self.uploads.append(path)
        self.oci[path] = b"drift" if self.corrupt == path else body
        return 201, {}, b""

    def execute(self, event="push", policy=POLICY):
        push = event == "push"
        f = self.f
        f.producer["status"] = f.build["state"] = f.build["children"][4]["state"] = "running" if push else "success"
        publisher = release.Publisher(policy, event, 42 if push else 43, 1 if push else 0,
                                      legacy.SHA, combined.Images(policy, ACCEPT))
        publisher.execute()

    def path(self, variant, tag=legacy.VERSION):
        return f"/v2/org/catalog-{variant}/manifests/{tag}"

    def test_both_variants_and_jvm_package_reuse_exact_bytes(self):
        self.execute()
        Path("build").rename("unavailable")
        self.execute("tag")
        self.execute("tag")
        for v, layout in self.layouts.items():
            for tag in (CANDIDATE, legacy.VERSION, layout.digest):
                self.assertEqual(self.oci[self.path(v, tag)], layout.manifest)
        self.assertEqual(len(self.uploads), 8)
        self.assertEqual(len(self.f.writes), 6)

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
        self.execute("tag")

    def test_refuse_conflicts_before_any_write(self):
        self.execute()
        before = (self.uploads.copy(), self.f.writes.copy())
        for v in oci.USERS:
            self.oci[self.path(v)] = b"conflict"
            with self.assertRaises(release.Refused):
                self.execute("tag")
            del self.oci[self.path(v)]
        self.f.store[legacy.FINAL + legacy.FILE] = b"conflict"
        with self.assertRaises(release.Refused):
            self.execute("tag")
        self.assertEqual(before, (self.uploads, self.f.writes))

    def test_resume_partial_without_overwrite(self):
        self.execute()
        self.stop_at = self.path("native")
        with self.assertRaises(TimeoutError):
            self.execute("tag")
        self.assertIn(self.path("jvm"), self.oci)
        self.assertNotIn(self.path("native"), self.oci)
        self.assertEqual(len(self.f.writes), 3)
        self.stop_at = None
        self.execute("tag")
        self.assertEqual(self.uploads.count(self.path("jvm")), 1)
        self.assertEqual(self.uploads.count(self.path("native")), 1)

    def test_missing_wrong_or_stale_physical_approval_and_reserved_version(self):
        self.execute()
        ACCEPT.unlink()
        with self.assertRaises(release.Refused):
            self.execute("tag")
        for key, value in [("hardware", "qemu"), ("acceptedBy", "other"), ("acceptedAt", self.f.now),
                           ("acceptedAt", 1), ("candidate", legacy.SHA + ".42.0"), ("version", "0.9.0"),
                           ("manifests", {"jvm": "wrong"}), ("image", "other")]:
            ACCEPT.write_bytes(encode({**self.acceptance, key: value}))
            with self.subTest(key=key), self.assertRaises(release.Refused):
                self.execute("tag")
        ACCEPT.write_bytes(encode(self.acceptance))
        with self.assertRaises(release.Refused):
            self.execute("tag", {**POLICY, "lastStableVersion": legacy.VERSION})
        self.assertEqual(len(self.uploads), 6)

    def test_proof_and_identity_must_match(self):
        for obj, key, value in [(self.step, "state", "failure"), (self.step, "started", 1),
                                (self.f.identity, "imageName", "other"), (self.logs[6][1], "type", 2),
                                (self.logs[6][0], "data", self.logs[6][3]["data"]),
                                (self.logs[6][2], "step_id", 2)]:
            with patch.dict(obj, {key: value}), self.assertRaises(release.Refused):
                self.execute()
        self.logs[6].append(self.logs[6][2])
        with self.assertRaises(release.Refused):
            self.execute()
        self.assertFalse(self.uploads or self.f.writes)

    def test_readback_drift_and_retained_proof(self):
        self.corrupt = self.path("jvm", CANDIDATE)
        with self.assertRaises(ValueError):
            self.execute()
        self.assertFalse(self.f.writes)
        self.oci[self.corrupt] = self.layouts["jvm"].manifest
        self.execute()
        proof = self.logs[5].pop()
        with self.assertRaises(release.Refused):
            self.execute("tag")
        self.logs[5].append(proof)
        self.oci[self.path("native", CANDIDATE)] = self.layouts["jvm"].manifest
        with self.assertRaises(release.Refused):
            self.execute("tag")
        self.assertNotIn(self.path("jvm"), self.oci)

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
        source = dict(commitSha=legacy.SHA, pipelineNumber=42, pipelineReruns=1)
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

    def test_workflow(self):
        workflow = Path(".woodpecker/build-jvm.yml").read_text()
        steps = {s.splitlines()[0]: s for s in workflow.split("\n  - name: ")[1:]}
        for step in ("prepare-oci-workspace", "prepare-native-sources", "build-oci-arm64"):
            self.assertIn("event: push\n        branch: main", steps[step])
            self.assertNotIn("from_secret", steps[step])
            self.assertNotIn("event: tag", steps[step])
        self.assertIn(worker.MANDREL, steps["prepare-native-sources"])
        self.assertEqual(steps["build-oci-arm64"].strip(), """build-oci-arm64
    image: aqk-oci-worker:2.20
    pull: false
    when:
      - event: push
        branch: main
    volumes:
      - /var/run/docker.sock:/var/run/docker.sock
      - /var/tmp/aqk-oci:/var/tmp/aqk-oci
      - /dev/shm/aqk-oci:/dev/shm/aqk-oci""")
        self.assertEqual(workflow.count("volumes:"), 1)
        self.assertEqual(workflow.count("docker.sock"), 2)
        self.assertIn("when:\n      - event: push\n        branch: main\n    settings:", steps["retain-candidate"])
        self.assertIn("when:\n      - event: tag\n        ref: refs/tags/v*\n    settings:", steps["promote-release"])
        self.assertEqual([k for k, v in steps.items() if "from_secret:" in v],
                         ["retain-candidate", "promote-release"])
        self.assertLess(workflow.index("name: build-oci-arm64"), workflow.index("name: retain-candidate"))
        self.assertEqual(len(list(Path(".woodpecker").glob("*.yml"))), 10)


if __name__ == "__main__":
    unittest.main()
