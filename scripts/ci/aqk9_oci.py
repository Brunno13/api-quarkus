"""Validate the single ARM64 image exported for each candidate before using its blobs."""
import hashlib
import json
from pathlib import Path
import re

MANIFEST = "application/vnd.oci.image.manifest.v1+json"
CONFIG = "application/vnd.oci.image.config.v1+json"
LAYER = "application/vnd.oci.image.layer.v1.tar+gzip"
DIGEST = r"sha256:[0-9a-f]{64}"
USERS = {"jvm": "185", "native": "1001"}
BASES = {
    "native": "sha256:1c719f166a37f33b92025b0120e668481a73a544938903cae29f5d96bbf8b33b",
    "jvm": "sha256:1b6aaa0c6a87d0edf75abdb4f57f52d49b3cd2a82bc23578323bec3c51aac1fe",
}
MANDREL = ("quay.io/quarkus/ubi9-quarkus-mandrel-builder-image:jdk-25@"
           "sha256:321e89a847d419f671c2ccab0ec572262ef48858cfb72174f18d2e0bc01e1a20")
MAX_JSON = 4 << 20
MAX_LAYER = 512 << 20


def check(condition):
    if not condition:
        raise ValueError("invalid ARM64 image")


def digest(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def labels(variant, image, service, version, commit, number, attempt, payload):
    result = {"org.opencontainers.image.version": version, "org.opencontainers.image.revision": commit,
              "org.opencontainers.image.title": image + "-" + variant,
              "org.opencontainers.image.base.digest": BASES[variant],
              "aqk.service": service, "aqk.pipeline": str(number), "aqk.reruns": str(attempt),
              "aqk.payload.sha256": payload}
    if variant == "native":
        result["aqk.mandrel.digest"] = MANDREL.split("@")[1]
    return result


def unique(pairs):
    result = dict(pairs)
    check(len(result) == len(pairs))
    return result


def document(data):
    check(0 < len(data) <= MAX_JSON)
    result = json.loads(data.decode("utf-8"), object_pairs_hook=unique)
    check(isinstance(result, dict))
    return result


def descriptor(item, media):
    check(item["mediaType"] == media and re.fullmatch(DIGEST, item["digest"])
          and type(item["size"]) is int and 0 < item["size"] <= (MAX_LAYER if media == LAYER else MAX_JSON)
          and not {"urls", "data", "artifactType"} & item.keys())
    if "platform" in item:
        platform = item["platform"]
        check(platform["os"] == "linux" and platform["architecture"] == "arm64"
              and platform.get("variant", "v8") == "v8")
    return item


def descriptors(raw):
    image = document(raw)
    check(image["schemaVersion"] == 2 and image["mediaType"] == MANIFEST
          and not {"subject", "artifactType"} & image.keys() and 1 <= len(image["layers"]) <= 128)
    return [descriptor(image["config"], CONFIG), *(descriptor(layer, LAYER) for layer in image["layers"])]


def configuration(raw, variant, count):
    obj = document(raw)
    check(obj["os"] == "linux" and obj["architecture"] == "arm64" and obj.get("variant", "v8") == "v8"
          and obj["config"]["User"] == USERS[variant] and obj["rootfs"]["type"] == "layers"
          and len(obj["rootfs"]["diff_ids"]) == count
          and all(re.fullmatch(DIGEST, d) for d in obj["rootfs"]["diff_ids"]))
    return obj["config"]


class Layout:
    def __init__(self, variant):
        self.root = Path("build/oci") / variant
        check(variant in USERS and all(not p.is_symlink() and p.is_dir()
                                       for p in (Path("build"), self.root.parent, self.root,
                                                 self.root / "blobs", self.root / "blobs/sha256")))
        check(document(self.read("oci-layout"))["imageLayoutVersion"] == "1.0.0")
        index = document(self.read("index.json"))
        check(index["schemaVersion"] == 2 and len(index["manifests"]) == 1)
        item = descriptor(index["manifests"][0], MANIFEST)
        self.manifest = self.blob(item)
        self.digest = item["digest"]
        self.items = descriptors(self.manifest)
        self.image_id = self.items[0]["digest"]
        self.config = configuration(self.blob(self.items[0]), variant, len(self.items) - 1)

    def read(self, name, limit=MAX_JSON):
        path = self.root / name
        check(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= limit)
        with path.open("rb") as stream:
            return stream.read(limit + 1)

    def blob(self, item):
        data = self.read("blobs/sha256/" + item["digest"][7:], item["size"])
        check(len(data) == item["size"] and digest(data) == item["digest"])
        return data

    def verify(self):
        for item in self.items:
            self.blob(item)
