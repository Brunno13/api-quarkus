"""Gitea Distribution API. Only the installed plugin may supply a package writer."""
import base64
import http.client
import re
import time
from urllib.parse import urlsplit

from aqk9_oci import DIGEST, MANIFEST, MAX_JSON, digest, document

RETRY_DELAYS = (1, 2)
TRANSIENT_STATUS = (500, 502, 503, 504)
TRANSIENT_ERRORS = (TimeoutError, OSError, http.client.HTTPException)


def require(ok):
    if not ok:
        raise ValueError("OCI registry verification failed")


class Registry:
    def __init__(self, origin, owner, name, writer=None):
        server = urlsplit(origin)
        require(server.scheme == "https" and server.hostname and not server.username and not server.password
                and origin == "https://" + server.netloc and re.fullmatch(r"[a-z0-9][a-z0-9._-]*", owner)
                and re.fullmatch(r"[a-z][a-z0-9-]*", name))
        self.server, self.origin = server, origin
        self.owner, self.name, self.writer = owner, name, writer
        self.root = f"/v2/{owner}/{name}/"
        self.tokens = {}

    def exchange(self, method, path, headers, body, limit):
        # Trusted origin only. No redirects, ambient credentials, proxy or server-selected auth endpoint.
        conn = http.client.HTTPSConnection(self.server.hostname, self.server.port, timeout=120)
        try:
            conn.request(method, path, body=body, headers=headers)
            res = conn.getresponse()
            data = res.read(limit + 1)
            require(len(data) <= limit)
            return res.status, res.headers, data
        finally:
            conn.close()

    def token(self, write):
        headers = {}
        if write:
            require(self.writer)
            credential = base64.b64encode((self.owner + ":" + self.writer).encode()).decode()
            headers["Authorization"] = "Basic " + credential
        scope = f"repository%3A{self.owner}%2F{self.name}%3Apull" + ("%2Cpush" if write else "")
        status, _, raw = self.exchange("GET", "/v2/token?service=container_registry&scope=" + scope,
                                       headers, None, MAX_JSON)
        require(status == 200)
        token = document(raw)["token"]
        require(isinstance(token, str) and re.fullmatch(r"[A-Za-z0-9._~+/=-]+", token))
        return token

    def call(self, method, suffix, *, data=None, media=None, limit=MAX_JSON):
        write = method in ("PUT", "POST")
        retryable = method in ("GET", "HEAD") or (method == "PUT" and suffix.startswith("manifests/"))
        attempts = len(RETRY_DELAYS) + 1 if retryable else 1
        for attempt in range(attempts):
            headers = {"Accept": MANIFEST if suffix.startswith("manifests/") else "*/*"}
            if media:
                headers["Content-Type"] = media
            if write not in self.tokens:
                self.tokens[write] = self.token(write)
            headers["Authorization"] = "Bearer " + self.tokens[write]
            try:
                status, response, raw = self.exchange(method, self.root + suffix, headers, data, limit)
            except TRANSIENT_ERRORS:
                if attempt >= attempts - 1:
                    raise
                time.sleep(RETRY_DELAYS[attempt])
                continue
            if status in TRANSIENT_STATUS and attempt < attempts - 1:
                time.sleep(RETRY_DELAYS[attempt])
                continue
            if status == 401:
                self.tokens.pop(write, None)
            return status, response, raw

    def manifest(self, ref, missing=False):
        require(re.fullmatch(DIGEST, ref) or re.fullmatch(r"[a-z0-9][a-z0-9.-]{0,127}", ref))
        status, headers, raw = self.call("GET", "manifests/" + ref)
        if status == 404 and missing:
            require(document(raw)["errors"][0]["code"] in ("MANIFEST_UNKNOWN", "NAME_UNKNOWN"))
            return None
        require(status == 200 and headers.get("Content-Type", "").split(";")[0] == MANIFEST
                and headers.get("Docker-Content-Digest") == digest(raw)
                and (":" not in ref or digest(raw) == ref))
        return raw

    def blob(self, item):
        expected = item["digest"]
        require(re.fullmatch(DIGEST, expected))
        status, _, raw = self.call("GET", "blobs/" + expected, limit=item["size"])
        require(status == 200 and len(raw) == item["size"] and digest(raw) == expected)
        return raw

    def ensure_blob(self, item, layout, approve):
        expected = item["digest"]
        require(re.fullmatch(DIGEST, expected))
        attempts = len(RETRY_DELAYS) + 1
        for attempt in range(attempts):
            status, _, _ = self.call("HEAD", "blobs/" + expected)
            require(status in (200, 404))
            if status == 200:
                break
            raw = layout.blob(item)
            approve()
            try:
                status, headers, _ = self.call("POST", "blobs/uploads/", data=b"")
                if status in TRANSIENT_STATUS and attempt < attempts - 1:
                    time.sleep(RETRY_DELAYS[attempt])
                    continue
                require(status == 202)
                location = headers["Location"]
                if location.startswith(self.origin + "/"):
                    location = location[len(self.origin):]
                require(re.fullmatch(re.escape(self.root) + r"blobs/uploads/[A-Za-z0-9_-]+", location))
                suffix = location[len(self.root):] + "?digest=" + expected
                status, _, _ = self.call("PUT", suffix, data=raw, media="application/octet-stream")
                if status in TRANSIENT_STATUS and attempt < attempts - 1:
                    time.sleep(RETRY_DELAYS[attempt])
                    continue
                require(status in (201, 409))
                break
            except TRANSIENT_ERRORS:
                if attempt >= attempts - 1:
                    raise
                time.sleep(RETRY_DELAYS[attempt])
        self.blob(item)

    def ensure_manifest(self, tag, raw, approve):
        approve()
        existing = self.manifest(tag, missing=True)
        require(existing is None or existing == raw)
        if existing is None:
            status, _, _ = self.call("PUT", "manifests/" + tag, data=raw, media=MANIFEST)
            require(status in (201, 409))
        self.verify(tag, raw)

    def tags(self):
        tags = []
        suffix = "tags/list?n=1000"
        for _ in range(20):
            status, headers, raw = self.call("GET", suffix)
            if status == 404:
                require(document(raw)["errors"][0]["code"] == "NAME_UNKNOWN")
                return []
            require(status == 200)
            body = document(raw)
            found = body.get("tags")
            require(body.get("name") == f"{self.owner}/{self.name}"
                    and (found is None or (isinstance(found, list) and all(isinstance(t, str) for t in found))))
            tags.extend(found or [])
            link = headers.get("Link")
            if not link:
                return tags
            match = re.search(r'<([^>]+)>;\s*rel="next"', link)
            if not match:
                return tags
            next_url = match.group(1)
            if next_url.startswith(self.origin + "/"):
                next_url = next_url[len(self.origin):]
            require(next_url.startswith(self.root + "tags/list?"))
            suffix = next_url[len(self.root):]
        raise ValueError("OCI tag pagination exceeded")

    def verify(self, tag, raw):
        require(self.manifest(tag) == raw and self.manifest(digest(raw)) == raw)
