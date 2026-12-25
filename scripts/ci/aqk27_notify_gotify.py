"""Best-effort Gotify notifications for protected release tag pipelines (AQK-27)."""
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

VERSION_TAG = re.compile(r"refs/tags/v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
DEFAULT_GOTIFY_URL = "https://gotify.brunnoserver.duckdns.org/message"
UTC_MINUS_3 = timezone(timedelta(hours=-3))

# Exact trigger words matching the Gotify visual indicators used by api-bun:
# started -> yellow, finished -> green, failed -> red.
TEMPLATES = {
    "start": ("Production pipeline started", 5),
    "success": ("Production pipeline finished successfully", 5),
    "failure": ("Production pipeline failed", 8),
}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def project_display_name(root=Path(".")):
    identity_file = root / "template/identity.json"
    if identity_file.is_file():
        data = json.loads(identity_file.read_bytes())
        service = str(data.get("serviceName", "")).strip()
        if service:
            return service[0].upper() + service[1:]
    return "Api-quarkus"


def format_message(stage, project, now=None):
    if stage not in TEMPLATES:
        raise ValueError(f"unsupported stage: {stage}")
    phrase, priority = TEMPLATES[stage]
    ts = (now or datetime.now(UTC_MINUS_3)).astimezone(UTC_MINUS_3).strftime("%d/%m/%Y %H:%M")
    return f"WoodpeckerCI \u00b7 {project} \u00b7 {phrase} \u00b7 {ts}", priority


def validate_gotify_url(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != "https" or not parsed.netloc or parsed.query or parsed.fragment:
        raise ValueError("invalid Gotify URL")
    return url


def send_notification(stage, env=None, root=Path("."), opener=None, now=None):
    env = os.environ if env is None else env
    if env.get("CI_PIPELINE_EVENT") != "tag" or not VERSION_TAG.fullmatch(env.get("CI_COMMIT_REF", "")):
        print("AQK27_GOTIFY=SKIP (context)", flush=True)
        return 0
    token = env.get("GOTIFY_TOKEN", "").strip()
    if not token:
        print("AQK27_GOTIFY=SKIP (unconfigured)", flush=True)
        return 0
    try:
        url = validate_gotify_url(env.get("GOTIFY_URL", DEFAULT_GOTIFY_URL).strip() or DEFAULT_GOTIFY_URL)
        project = project_display_name(root)
        message, priority = format_message(stage, project, now=now)
        payload = json.dumps({
            "title": "WoodpeckerCI",
            "message": message,
            "priority": priority,
        }).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=payload,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json",
                "X-Gotify-Key": token,
            },
        )
        client = opener or urllib.request.build_opener(NoRedirect())
        with client.open(req, timeout=10) as resp:
            status = getattr(resp, "status", 200)
            if 200 <= status < 300:
                print(f"AQK27_GOTIFY=SENT stage={stage}", flush=True)
            else:
                print(f"AQK27_GOTIFY=WARN status={status}", flush=True)
    except urllib.error.HTTPError as err:
        code = err.code
        err.close()
        print(f"AQK27_GOTIFY=WARN status={code}", flush=True)
    except Exception as err:
        print(f"AQK27_GOTIFY=WARN error={type(err).__name__}", flush=True)
    return 0


def main(argv=None):
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 1 or args[0] not in TEMPLATES:
        sys.stderr.write("Usage: aqk27_notify_gotify.py <start|success|failure>\n")
        return 2
    return send_notification(args[0])


if __name__ == "__main__":
    sys.exit(main())
