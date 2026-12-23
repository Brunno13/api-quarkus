"""Direct release approval and publication of a fast-jar and two single-platform OCI manifests."""
import os
import re
import time
from urllib.parse import urlsplit

from aqk8_release import HASH, VERSION, WEEK, one, require
from aqk9_oci import DIGEST, USERS, Layout, digest, labels
from aqk9_registry import Registry


class Images:
    def __init__(self, policy):
        self.image = policy["image"]
        require(re.fullmatch(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", self.image), "invalid OCI policy")
        self.approved = None
        self.targets = {}

    def check_oci_floor(self, publisher, version):
        current = tuple(map(int, version.split(".")))
        for variant in USERS:
            registry = Registry(publisher.gitea, publisher.owner, self.image + "-" + variant)
            for tag in registry.tags():
                if re.fullmatch(VERSION, tag):
                    other = tuple(map(int, tag.split(".")))
                    require(other <= current, "downgraded or reserved stable version")

    def authorize(self, publisher, version, run, inventory):
        build = one(run["workflows"], "build-jvm", run["status"])
        http = one(build["children"], "http-e2e-prod", "success")
        step = one(build["children"], "build-oci-arm64", "success")
        require(http["finished"] <= step["started"] <= step["finished"] <= time.time()
                and time.time() - step["finished"] < WEEK, "stale OCI evidence")
        log = publisher.step_log(run, step)
        require("AQK9_FAIL" not in log and "AQK9_OCI=FAIL" not in log, "failed OCI build")
        number, attempt = run["number"], run["rerun_count"]
        proof = {}
        for variant in USERS:
            pattern = (rf"^AQK9_OCI=PASS VARIANT={variant} MANIFEST=({DIGEST}) CONFIG=({DIGEST}) "
                       rf"PAYLOAD=({HASH})\r?$")
            matches = re.findall(pattern, log, re.MULTILINE)
            require(len(matches) == 1 and log.splitlines().count("AQK9_PASS=" + variant) == 1,
                    "missing or duplicate OCI evidence")
            proof[variant] = matches[0]
        runtime = re.findall(r"^AQK9_IMAGE=(" + DIGEST + r")\r?$", log, re.MULTILINE)
        require(len(runtime) == 2 and all(value in proof[v][:2] for v, value in zip(USERS, runtime)),
                "untested runtime image")
        require(proof["jvm"][2] == inventory and proof["jvm"][0] != proof["native"][0]
                and proof["jvm"][1] != proof["native"][1], "OCI content mismatch")
        self.check_oci_floor(publisher, version)
        current = (version, number, attempt, proof)
        require(self.approved is None or self.approved == current, "OCI approval changed")
        self.approved = current

    def publish(self, publisher, approve):
        version, number, attempt, proof = self.approved
        self.tag = version
        writer = os.environ["PLUGIN_RELEASE_WRITE"]
        require(writer, "missing registry credential")
        # Preflight both complete local layouts and remote destinations before any upload.
        for variant, (expected, image_id, payload) in proof.items():
            registry = Registry(publisher.gitea, publisher.owner, self.image + "-" + variant, writer)
            layout = Layout(variant)
            layout.verify()
            raw = layout.manifest
            require(digest(raw) == expected, "unexpected image manifest")
            items = layout.items
            require(items[0]["digest"] == image_id, "untested image config")
            config = layout.config
            expected_labels = labels(variant, self.image, publisher.service, version, publisher.commit,
                                     number, attempt, payload)
            require(expected_labels.items() <= config["Labels"].items(), "wrong OCI provenance")
            target = registry.manifest(self.tag, missing=True)
            require(target is None or target == raw, "conflicting image destination")
            self.targets[variant] = (registry, raw, layout)

        for registry, raw, layout in self.targets.values():
            for item in layout.items:
                registry.ensure_blob(item, layout, approve)
            registry.ensure_manifest(self.tag, raw, approve)
        self.verify()

    def verify(self):
        for registry, raw, _ in self.targets.values():
            registry.verify(self.tag, raw)

    def report(self, publisher, version, package_sha256):
        host = urlsplit(publisher.gitea).netloc
        refs = {}
        for variant, (_, raw, _) in self.targets.items():
            manifest = digest(raw)
            refs[variant] = f"{host}/{publisher.owner}/{self.image}-{variant}@{manifest}"
            print(f"AQK9_PUBLISHED={variant} MANIFEST={manifest}")
        print(f"===== AQK20 RELEASE v{version} (PORTAINER) =====")
        print(f"image: {refs['native']}")
        print(f"# JVM alternative: image: {refs['jvm']}")
        print(f"# Generic JVM SHA256: {package_sha256}")
        print("===============================================")
