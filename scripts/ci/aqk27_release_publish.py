"""Idempotent Gitea/GitHub releases and tag-only GitHub push-mirror (AQK-27)."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

VERSION_RE = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
SHA256_RE = re.compile(r"[0-9a-f]{64}")
DIGEST_RE = re.compile(r"sha256:[0-9a-f]{64}")
REPO_SLUG_RE = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
SHA1_RE = re.compile(r"[0-9a-f]{40}")
ASSET_NAME_RE = re.compile(r"[A-Za-z0-9._-]+")
RETRY_DELAYS = (1, 2)
TRANSIENT_STATUS = (500, 502, 503, 504)
GIT_TIMEOUT_SECONDS = 120


class ReleaseError(RuntimeError):
    """Controlled failure without ever leaking credentials or tokens."""


def require(ok, reason):
    if not ok:
        raise ReleaseError(reason)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def resolve_forge_origin(env):
    for key in ("GITEA_URL", "CI_FORGE_URL", "CI_REPO_URL"):
        raw = env.get(key, "").strip()
        if not raw:
            continue
        parsed = urllib.parse.urlsplit(raw)
        if parsed.scheme == "https" and parsed.netloc and not parsed.username and not parsed.password:
            return f"https://{parsed.netloc}"
    return ""


def load_context(env, root=Path(".")):
    require(env.get("CI_PIPELINE_EVENT") == "tag", "not a tag event")
    commit = env.get("CI_COMMIT_SHA", "")
    require(SHA1_RE.fullmatch(commit), "invalid commit sha")
    identity = json.loads((root / "template/identity.json").read_bytes())
    service = identity["serviceName"]
    image = identity["imageName"]
    version = identity["projectVersion"]
    require(VERSION_RE.fullmatch(version), "invalid projectVersion")
    tag = f"v{version}"
    require(env.get("CI_COMMIT_REF") == f"refs/tags/{tag}", "tag ref mismatch")
    return {
        "service": service,
        "image": image,
        "version": version,
        "tag": tag,
        "commit": commit,
    }


def read_oci_digest(root, variant):
    index_path = root / "build/oci" / variant / "index.json"
    require(index_path.is_file() and not index_path.is_symlink(), f"missing {variant} OCI index")
    data = json.loads(index_path.read_bytes())
    manifests = data.get("manifests", [])
    require(len(manifests) == 1, f"unexpected {variant} manifest count")
    digest = manifests[0].get("digest", "")
    require(DIGEST_RE.fullmatch(digest), f"invalid {variant} manifest digest")
    return digest


def collect_artifacts(root, ctx):
    base = f"{ctx['service']}-{ctx['version']}-jvm"
    artifacts_dir = root / "build/artifacts"
    archive = artifacts_dir / f"{base}.tar.gz"
    checksum = artifacts_dir / f"{base}.tar.gz.sha256"
    metadata = artifacts_dir / f"{base}.json"
    evidence = root / "build/e2e-result.json"
    for path in (archive, checksum, metadata, evidence):
        require(path.is_file() and not path.is_symlink() and path.stat().st_size > 0, f"missing artifact {path.name}")
    archive_bytes = archive.read_bytes()
    checksum_bytes = checksum.read_bytes()
    evidence_bytes = evidence.read_bytes()
    meta = json.loads(metadata.read_bytes())
    evidence_doc = json.loads(evidence_bytes)
    archive_sha = sha256_bytes(archive_bytes)
    require("httpE2e" not in meta and {**meta, "httpE2e": "passed"} == evidence_doc,
            "evidence json differs from candidate metadata")
    require(meta.get("sha256") == archive_sha, "archive metadata sha256 mismatch")
    require(checksum_bytes == f"{archive_sha}  {archive.name}\n".encode("ascii"), "checksum file mismatch")
    # Attach exact bytes published by publish-release (e2e-result.json as <base>.json).
    return {
        "assets": (
            (archive.name, archive_bytes),
            (checksum.name, checksum_bytes),
            (metadata.name, evidence_bytes),
        ),
        "jvm_archive_sha256": archive_sha,
        "jvm_digest": read_oci_digest(root, "jvm"),
        "native_digest": read_oci_digest(root, "native"),
    }


def git_run(root, *args, extra_env=None, timeout=GIT_TIMEOUT_SECONDS):
    cmd = ["git", "-c", f"safe.directory={root.resolve()}", *args]
    run_env = os.environ.copy()
    if extra_env:
        run_env.update(extra_env)
    return subprocess.run(
        cmd,
        cwd=root,
        env=run_env,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        timeout=timeout,
    )


def ensure_full_history(root):
    shallow = git_run(root, "rev-parse", "--is-shallow-repository")
    if shallow.returncode == 0 and shallow.stdout.strip() == "true":
        git_run(root, "fetch", "--unshallow", "--tags", "--quiet")
    else:
        git_run(root, "fetch", "--tags", "--quiet")


def build_changelog(root):
    ensure_full_history(root)
    prev = git_run(root, "describe", "--tags", "--abbrev=0", "HEAD^")
    prev_tag = prev.stdout.strip() if prev.returncode == 0 else ""
    log_range = f"{prev_tag}..HEAD" if prev_tag else "HEAD"
    log = git_run(root, "log", "--pretty=format:- %h %s", log_range)
    lines = log.stdout.strip() if log.returncode == 0 else ""
    if not lines:
        lines = "- No new commits recorded for this release."
    return prev_tag, lines


def format_gitea_body(ctx, artifacts, changelog, forge_origin, owner):
    registry = urllib.parse.urlsplit(forge_origin).netloc
    version = ctx["version"]
    service = ctx["service"]
    image = ctx["image"]
    native_ref = f"{registry}/{owner}/{image}-native@{artifacts['native_digest']}"
    jvm_ref = f"{registry}/{owner}/{image}-jvm@{artifacts['jvm_digest']}"
    return (
        f"Automated release published by Woodpecker CI for `{ctx['tag']}` (`{ctx['commit'][:12]}`).\n\n"
        "### Published Registry Packages\n\n"
        "| Package | Version / Tag | Digest / SHA-256 |\n"
        "| --- | --- | --- |\n"
        f"| `{service}` (Generic JVM) | `{version}` | `sha256:{artifacts['jvm_archive_sha256']}` |\n"
        f"| `{image}-native` (OCI ARM64) | `{version}` | `{artifacts['native_digest']}` |\n"
        f"| `{image}-jvm` (OCI ARM64) | `{version}` | `{artifacts['jvm_digest']}` |\n\n"
        "### Portainer Deployment Reference\n\n"
        "```yaml\n"
        f"image: {native_ref}\n"
        f"# JVM alternative: image: {jvm_ref}\n"
        "```\n\n"
        "---\n\n"
        "### Changelog\n\n"
        f"{changelog}\n"
    )


def format_github_body(ctx, artifacts, changelog, private_host=""):
    version = ctx["version"]
    service = ctx["service"]
    image = ctx["image"]
    body = (
        f"Automated release published for `{ctx['tag']}` (`{ctx['commit'][:12]}`).\n\n"
        "### Published Artifacts & Digests\n\n"
        "| Artifact | Version | Digest / SHA-256 |\n"
        "| --- | --- | --- |\n"
        f"| `{service}` (Generic JVM archive, attached) | `{version}` | `sha256:{artifacts['jvm_archive_sha256']}` |\n"
        f"| `{image}-native` (Linux ARM64 OCI) | `{version}` | `{artifacts['native_digest']}` |\n"
        f"| `{image}-jvm` (Linux ARM64 OCI) | `{version}` | `{artifacts['jvm_digest']}` |\n\n"
        "---\n\n"
        "### Changelog\n\n"
        f"{changelog}\n"
    )
    if private_host:
        require(private_host.lower() not in body.lower(), "private host leaked into public release body")
    return body


def http_request(opener, method, url, headers, data=None, timeout=60):
    parsed = urllib.parse.urlsplit(url)
    require(parsed.scheme == "https" and bool(parsed.netloc), "https required")
    attempts = len(RETRY_DELAYS) + 1
    for attempt in range(attempts):
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with opener.open(req, timeout=timeout) as resp:
                status = getattr(resp, "status", 200)
                body = resp.read()
        except urllib.error.HTTPError as err:
            try:
                status = err.code
                body = err.read()
            finally:
                err.close()
        except (TimeoutError, OSError, urllib.error.URLError):
            if attempt >= attempts - 1:
                raise ReleaseError(f"HTTP transport error on {method}") from None
            time.sleep(RETRY_DELAYS[attempt])
            continue
        if status in TRANSIENT_STATUS and attempt < attempts - 1:
            time.sleep(RETRY_DELAYS[attempt])
            continue
        return status, body
    raise ReleaseError(f"HTTP retries exhausted on {method}")


def multipart_file(field_name, filename, content):
    require(ASSET_NAME_RE.fullmatch(filename) is not None, "invalid asset filename")
    boundary = "----aqk27-" + secrets.token_hex(12)
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode("utf-8") + content + f"\r\n--{boundary}--\r\n".encode("utf-8")
    return body, f"multipart/form-data; boundary={boundary}"


def parse_asset_list(raw, label):
    data = json.loads(raw)
    if data is None:
        return []
    require(isinstance(data, list), f"invalid {label} assets response")
    return data


def publish_gitea_release(env, root=Path("."), opener=None):
    ctx = load_context(env, root)
    token = env.get("GITEA_TOKEN", "").strip()
    if not token:
        print("AQK27_GITEA_RELEASE=SKIP (unconfigured)", flush=True)
        return 0
    forge_origin = resolve_forge_origin(env)
    owner = env.get("CI_REPO_OWNER", "").strip()
    repo = env.get("CI_REPO_NAME", "").strip()
    require(bool(forge_origin) and bool(owner) and bool(repo), "missing Gitea repository context")

    artifacts = collect_artifacts(root, ctx)
    _, changelog = build_changelog(root)
    body = format_gitea_body(ctx, artifacts, changelog, forge_origin, owner)

    client = opener or urllib.request.build_opener(NoRedirect())
    api_base = f"{forge_origin}/api/v1/repos/{owner}/{repo}/releases"
    headers = {"Authorization": f"token {token}", "Accept": "application/json"}
    tag_enc = urllib.parse.quote(ctx["tag"], safe="")
    payload = json.dumps({
        "tag_name": ctx["tag"],
        "name": f"Version {ctx['tag']}",
        "body": body,
        "draft": False,
        "prerelease": False,
    }).encode("utf-8")

    status, raw = http_request(client, "GET", f"{api_base}/tags/{tag_enc}", headers)
    if status == 200:
        release_id = json.loads(raw).get("id")
        require(isinstance(release_id, int), "invalid existing Gitea release id")
        st_up, raw_up = http_request(client, "PATCH", f"{api_base}/{release_id}",
                                     {**headers, "Content-Type": "application/json"}, payload)
        require(st_up == 200, f"Gitea release update failed ({st_up})")
        release_data = json.loads(raw_up)
    elif status == 404:
        st_cr, raw_cr = http_request(client, "POST", api_base,
                                     {**headers, "Content-Type": "application/json"}, payload)
        require(st_cr == 201, f"Gitea release creation failed ({st_cr})")
        release_data = json.loads(raw_cr)
    else:
        raise ReleaseError(f"Gitea release lookup failed ({status})")

    release_id = release_data.get("id")
    require(isinstance(release_id, int), "missing Gitea release id")
    assets_url = f"{api_base}/{release_id}/assets"
    st_list, raw_list = http_request(client, "GET", assets_url, headers)
    require(st_list == 200, f"Gitea assets list failed ({st_list})")
    existing = parse_asset_list(raw_list, "Gitea")

    for name, content in artifacts["assets"]:
        for item in existing:
            if item.get("name") == name and isinstance(item.get("id"), int):
                st_del, _ = http_request(client, "DELETE", f"{assets_url}/{item['id']}", headers)
                require(st_del in (200, 204), f"Gitea asset delete failed ({st_del})")
        mp_body, mp_ct = multipart_file("attachment", name, content)
        name_enc = urllib.parse.quote(name, safe="")
        st_ul, raw_ul = http_request(client, "POST", f"{assets_url}?name={name_enc}",
                                     {**headers, "Content-Type": mp_ct}, mp_body, timeout=120)
        require(st_ul == 201, f"Gitea asset upload failed ({st_ul})")
        uploaded = json.loads(raw_ul)
        require(uploaded.get("name") == name and isinstance(uploaded.get("id"), int), "Gitea asset unconfirmed")

    print(f"AQK27_GITEA_RELEASE=PASS tag={ctx['tag']} id={release_id} assets={len(artifacts['assets'])}", flush=True)
    return 0


def mirror_to_github(env, root=Path(".")):
    ctx = load_context(env, root)
    token = env.get("GITHUB_TOKEN", "").strip()
    gh_repo = env.get("GITHUB_REPO", "").strip()
    if not token or not gh_repo:
        print("AQK27_GITHUB_MIRROR=SKIP (unconfigured)", flush=True)
        return 0
    require(REPO_SLUG_RE.fullmatch(gh_repo), "invalid GITHUB_REPO")
    ensure_full_history(root)

    # Pass auth via Git environment variables so the token never appears in argv or .git/config.
    auth_b64 = base64.b64encode(f"x-access-token:{token}".encode("utf-8")).decode("ascii")
    extra_env = {
        "GIT_CONFIG_COUNT": "1",
        "GIT_CONFIG_KEY_0": "http.https://github.com/.extraheader",
        "GIT_CONFIG_VALUE_0": f"Authorization: Basic {auth_b64}",
        "GIT_TERMINAL_PROMPT": "0",
    }
    remote_url = f"https://github.com/{gh_repo}.git"
    tag_ref = f"refs/tags/{ctx['tag']}"
    has_tag = git_run(root, "rev-parse", "--verify", "--quiet", tag_ref)
    tag_refspec = f"{tag_ref}:{tag_ref}" if has_tag.returncode == 0 else f"HEAD:{tag_ref}"

    for refspec, label in (("HEAD:refs/heads/main", "main"), (tag_refspec, "tag")):
        res = git_run(root, "push", remote_url, refspec, extra_env=extra_env)
        require(res.returncode == 0, f"GitHub push failed ({label}, rc={res.returncode})")

    print(f"AQK27_GITHUB_MIRROR=PASS repo={gh_repo} tag={ctx['tag']}", flush=True)
    return 0


def publish_github_release(env, root=Path("."), opener=None):
    ctx = load_context(env, root)
    token = env.get("GITHUB_TOKEN", "").strip()
    gh_repo = env.get("GITHUB_REPO", "").strip()
    if not token or not gh_repo:
        print("AQK27_GITHUB_RELEASE=SKIP (unconfigured)", flush=True)
        return 0
    require(REPO_SLUG_RE.fullmatch(gh_repo), "invalid GITHUB_REPO")

    forge_origin = resolve_forge_origin(env)
    private_host = urllib.parse.urlsplit(forge_origin).netloc if forge_origin else ""
    artifacts = collect_artifacts(root, ctx)
    _, changelog = build_changelog(root)
    body = format_github_body(ctx, artifacts, changelog, private_host=private_host)

    client = opener or urllib.request.build_opener(NoRedirect())
    api_base = f"https://api.github.com/repos/{gh_repo}/releases"
    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": f"{ctx['service']}-release-bot",
    }
    tag_enc = urllib.parse.quote(ctx["tag"], safe="")
    payload = json.dumps({
        "tag_name": ctx["tag"],
        "name": f"Version {ctx['tag']}",
        "body": body,
        "draft": False,
        "prerelease": False,
    }).encode("utf-8")

    status, raw = http_request(client, "GET", f"{api_base}/tags/{tag_enc}", headers)
    if status == 200:
        release_id = json.loads(raw).get("id")
        require(isinstance(release_id, int), "invalid existing GitHub release id")
        st_up, raw_up = http_request(client, "PATCH", f"{api_base}/{release_id}",
                                     {**headers, "Content-Type": "application/json"}, payload)
        require(st_up == 200, f"GitHub release update failed ({st_up})")
        release_data = json.loads(raw_up)
    elif status == 404:
        st_cr, raw_cr = http_request(client, "POST", api_base,
                                     {**headers, "Content-Type": "application/json"}, payload)
        require(st_cr == 201, f"GitHub release creation failed ({st_cr})")
        release_data = json.loads(raw_cr)
    else:
        raise ReleaseError(f"GitHub release lookup failed ({status})")

    release_id = release_data.get("id")
    require(isinstance(release_id, int), "missing GitHub release id")
    st_list, raw_list = http_request(client, "GET", f"{api_base}/{release_id}/assets", headers)
    require(st_list == 200, f"GitHub assets list failed ({st_list})")
    existing = parse_asset_list(raw_list, "GitHub")

    upload_base = f"https://uploads.github.com/repos/{gh_repo}/releases/{release_id}/assets"
    for name, content in artifacts["assets"]:
        for item in existing:
            if item.get("name") == name and isinstance(item.get("id"), int):
                st_del, _ = http_request(client, "DELETE", f"{api_base}/assets/{item['id']}", headers)
                require(st_del in (200, 204), f"GitHub asset delete failed ({st_del})")
        name_enc = urllib.parse.quote(name, safe="")
        st_ul, raw_ul = http_request(client, "POST", f"{upload_base}?name={name_enc}",
                                     {**headers, "Content-Type": "application/octet-stream"},
                                     content, timeout=120)
        require(st_ul == 201, f"GitHub asset upload failed ({st_ul})")
        uploaded = json.loads(raw_ul)
        require(uploaded.get("name") == name and isinstance(uploaded.get("id"), int), "GitHub asset unconfirmed")

    print(f"AQK27_GITHUB_RELEASE=PASS repo={gh_repo} tag={ctx['tag']} id={release_id} assets={len(artifacts['assets'])}",
          flush=True)
    return 0


def main(argv=None):
    args = sys.argv[1:] if argv is None else argv
    actions = {
        "gitea-release": publish_gitea_release,
        "github-mirror": mirror_to_github,
        "github-release": publish_github_release,
    }
    if len(args) != 1 or args[0] not in actions:
        sys.stderr.write("Usage: aqk27_release_publish.py <gitea-release|github-mirror|github-release>\n")
        return 2
    try:
        return actions[args[0]](os.environ)
    except ReleaseError as err:
        sys.stderr.write(f"AQK27_RELEASE=FAIL ({err})\n")
        return 1
    except Exception as err:
        sys.stderr.write(f"AQK27_RELEASE=FAIL ({type(err).__name__})\n")
        return 1


if __name__ == "__main__":
    sys.exit(main())
