"""Joint approval of a tested fast-jar and two single-platform OCI manifests."""
import os
import re
import time

from aqk8_release import HASH, VERSION, WEEK, one, read_file, require
from aqk9_oci import DIGEST, USERS, Layout, configuration, descriptors, digest, document, labels
from aqk9_registry import Registry


class Images:
    def __init__(self, policy, acceptance):
        self.image = policy["image"]
        self.floor = policy["lastStableVersion"]
        require(re.fullmatch(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", self.image)
                and re.fullmatch(VERSION, self.floor), "invalid OCI policy")
        self.acceptance = acceptance
        self.approved = None
        self.targets = {}

    def authorize(self, publisher, version, run, trigger, inventory):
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
        candidate = f"{publisher.commit}.{number}.{attempt}"
        if publisher.event == "tag":
            retained = one(build["children"], "retain-candidate", "success")
            require(step["finished"] <= retained["started"] <= retained["finished"] <= build["finished"],
                    "invalid retention timing")
            lines = publisher.step_log(run, retained).splitlines()
            require(tuple(map(int, version.split("."))) > tuple(map(int, self.floor.split("."))),
                    "reserved stable version")
            acceptance = document(read_file(self.acceptance))
            when = acceptance["acceptedAt"]
            require(type(when) is int and run["finished"] <= when <= trigger["created"] <= time.time()
                    and acceptance["acceptedBy"] in publisher.maintainers, "invalid hardware acceptance")
            digests = {v: proof[v][0] for v in USERS}
            require(acceptance == dict(repository=publisher.repo, image=self.image, version=version,
                                       candidate=candidate, platform="linux/arm64", hardware="physical",
                                       manifests=digests, acceptedBy=acceptance["acceptedBy"], acceptedAt=when),
                    "hardware acceptance mismatch")
            for v in USERS:
                require(lines.count(f"AQK9_RETAINED={v} MANIFEST={digests[v]}") == 1, "retention not proven")
        current = (version, number, attempt, candidate, proof)
        require(self.approved is None or self.approved == current, "OCI approval changed")
        self.approved = current

    def publish(self, publisher, approve):
        version, number, attempt, candidate, proof = self.approved
        push = publisher.event == "push"
        self.tag = candidate if push else version
        self.candidate = candidate
        writer = os.environ["PLUGIN_RETAIN_WRITE" if push else "PLUGIN_RELEASE_WRITE"]
        require(writer, "missing registry credential")
        # Preflight both complete sources and destinations before any upload.
        for variant, (expected, image_id, payload) in proof.items():
            registry = Registry(publisher.gitea, publisher.owner, self.image + "-" + variant, writer)
            layout = Layout(variant) if push else None
            if push:
                layout.verify()
                raw = layout.manifest
            else:
                raw = registry.manifest(candidate)
            require(digest(raw) == expected, "unexpected image manifest")
            if not push:
                registry.verify(candidate, raw)
            items = descriptors(raw)
            require(items[0]["digest"] == image_id, "untested image config")
            config = layout.config if push else configuration(registry.blob(items[0]), variant, len(items) - 1)
            expected_labels = labels(variant, self.image, publisher.service, version, publisher.commit,
                                     number, attempt, payload)
            require(expected_labels.items() <= config["Labels"].items(), "wrong OCI provenance")
            if not push:
                for layer in items[1:]:
                    registry.blob(layer)
            target = registry.manifest(self.tag, missing=True)
            require(target is None or target == raw, "conflicting image destination")
            self.targets[variant] = (registry, raw, layout)

        for registry, raw, layout in self.targets.values():
            if push:
                for item in layout.items:
                    registry.ensure_blob(item, layout, approve)
            else:
                self.verify_candidates()
            registry.ensure_manifest(self.tag, raw, approve)
        self.verify()

    def verify_candidates(self):
        for registry, raw, _ in self.targets.values():
            registry.verify(self.candidate, raw)

    def verify(self):
        self.verify_candidates()
        for registry, raw, _ in self.targets.values():
            if self.tag != self.candidate:
                registry.verify(self.tag, raw)

    def report(self):
        event = "RETAINED" if self.tag == self.candidate else "PROMOTED"
        for variant, (_, raw, _) in self.targets.items():
            print(f"AQK9_{event}={variant} MANIFEST={digest(raw)}")
