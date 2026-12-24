# ARM64 builds on the existing Linux runner

Use the existing Linux agent, Docker engine, Buildx builder, images and caches.
The [build-jvm workflow](../.woodpecker/build-jvm.yml) declares the three
host mounts directly on the installed worker. The [publisher](oci-publication.md)
runs separately and receives no Docker access.

## Administrative trust

The Docker socket grants administrative control of the host. This workflow
assumes supervised runs, trusted administrators and human review of workflow
changes. Review the exact revision before running or restarting it. Use the
reviewed local image IDs and avoid command or environment overrides.

| Event | Behavior of the reviewed workflow |
| --- | --- |
| PR targeting main | Build and verify the JVM package without host mounts or publication credentials |
| Push to protected main | Run the ten gates and disposable JVM `http-e2e-prod` without host mounts, Native/OCI builds or publication credentials |
| Protected version tag | Only `build-oci-arm64` gets the three fixed mounts (without credentials). Only `publish-release` receives the writer and tag policy reader (without Docker socket) |

These conditions describe the checked-in YAML. A modified workflow can
request different mounts before the worker starts. The plugin validates its
own invocation and cannot restrict other steps or users of the shared daemon.
External YAML enforcement, volume trust and isolation across projects are
deferred to AQK-18. Forks should enable this path only if their administrators
accept this risk.

## Administrative worker installation

Use the [worker Dockerfile](../tools/oci-worker/Dockerfile) in an empty
administrative build context. Verify the local Python base ID, Docker CLI
and Buildx plugin binaries from the runner. Copy the binaries as `docker`
and `docker-buildx`, the six reviewed Python modules listed in the Dockerfile
(`aqk8_jvm.py`, `aqk8_release.py`, `aqk9_worker.py`, `aqk9_oci.py`,
`aqk9_oci_e2e.py`, `aqk9_build.py`), and the credential-free installation policy
(`publisher.json`). Populate `assets/` with the two pinned Dockerfiles in
[TRUSTED_ASSETS](../scripts/ci/aqk9_worker.py) (`src/main/docker/Dockerfile.jvm`
and `src/main/docker/Dockerfile.native-arm64`), preserving relative paths and LF
endings. Exclude checkout state and credentials.

### Security boundary for isolated lab inputs (AQK-25)

Migrations (`db/migrations/V*.js`, `db/migrations/auth_session_indexes.js`) and
E2E probes (`scripts/ci/AqkHttpE2e.java`, `scripts/ci/AqkOciE2e.java`,
`scripts/ci/aqk8_mongodb_check.js`) are **no longer pinned inside the worker
image**. They are staged from the checkout during a tag release so feature PRs
adding migrations or E2E checks do not require manual VM104 rebuilds.

**Invariants that keep this boundary safe (never weaken in future changes):**
- `aqk9_worker.py` verifies via Gitea and Woodpecker APIs that the run is an
  authorized **protected `refs/tags/v*` tag** on **protected `main`** with
  **10/10 passing push checks** on the exact same SHA before staging anything.
- Every staged file must be a regular file inside the workspace (symlinks,
  hardlinks, path traversal and non-matching migration names are rejected).
- Isolated inputs never run in the worker process or with `/var/run/docker.sock`:
  they execute only inside disposable `mongo` and non-root `probe` containers on
  an `--internal` Docker network without publication credentials.
- The 6 Python worker modules and the 2 image Dockerfiles remain pinned in
  `aqk-oci-worker:2.20`. Never allow CI to rebuild or retag the worker image.

### Supervised rebuild procedure (when pinned worker files change)

Run a supervised offline rebuild on the build host **only** when one of the 8
pinned files (`aqk8_jvm.py`, `aqk8_release.py`, `aqk9_worker.py`, `aqk9_oci.py`,
`aqk9_oci_e2e.py`, `aqk9_build.py`, `Dockerfile.jvm`, `Dockerfile.native-arm64`)
or `tools/oci-worker/Dockerfile` changes:

```bash
# 1. Preserve the current image for rollback and copy existing binaries/policy
sudo docker ps --filter ancestor=aqk-oci-worker:2.20
OLD_ID="$(sudo docker image inspect -f '{{.Id}}' aqk-oci-worker:2.20)"
sudo docker tag "$OLD_ID" aqk-oci-worker:rollback-prev
WORK="$(sudo mktemp -d /root/aqk-worker.XXXXXXXX)"
CID="$(sudo docker create aqk-oci-worker:rollback-prev)"
sudo docker cp "$CID:/usr/bin/docker" "$WORK/docker"
sudo docker cp "$CID:/usr/libexec/docker/cli-plugins/docker-buildx" "$WORK/docker-buildx"
sudo docker cp "$CID:/opt/aqk/." "$WORK/"
sudo docker rm -f "$CID" >/dev/null

# 2. Copy the reviewed tools/oci-worker/Dockerfile into $WORK/Dockerfile,
#    keep only the two pinned Dockerfiles under $WORK/assets/src/main/docker/
#    (removing any obsolete assets/db or assets/scripts entries from pre-AQK-25 images),
#    and replace only the SHA-256-verified updated files in $WORK (mode 0444, root:root).
# 3. Build offline and verify manifest diff + negative credential boundary
NEW_ID="$(sudo docker build --network=none --pull=false --provenance=false -q "$WORK")"
sudo docker run --rm --network=none --read-only --cap-drop=ALL \
  -e CI_PIPELINE_EVENT=push -e CI_REPO=<owner>/<repo> "$NEW_ID"
# Must exit 1 with: AQK9_OCI=FAIL (Refused)

# 4. Promote after verifying the manifest diff
sudo docker tag "$NEW_ID" aqk-oci-worker:2.20
```

Build offline with `docker build --network=none --pull=false --provenance=false -q .`.
Verify image ID, installed file hashes, ownership and permissions. Check the
fixed isolated Python entrypoint, empty command and `pull: false`. Refuse
overrides, additional settings, publication credentials and user-supplied
environment. The plugin checks the active repository, protected main revision, matching
release tag, authorized sender, passing 10/10 push checks on that commit,
pipeline, attempt, workflow, step and prior evidence via public trusted APIs
before building and before returning the two OCI layouts. It copies selected
inputs as data, rejects links and compares the pinned Dockerfiles with the
installed bytes.
Checkout code runs only in steps or child containers without Docker access.

Use the default Buildx builder with a containerd image store and OCI directory
export. Preload the pinned Mandrel and MongoDB images and verify the local
Java 21 probe image ID. Inspect Mandrel with
`docker image inspect --platform=linux/arm64` to select the ARM64 image
within the pinned index. Allow resolution of the pinned runtime bases.
On x86, provision only the required static AArch64 interpreter using the
existing [systemd-binfmt](https://www.freedesktop.org/software/systemd/man/latest/binfmt.d.html).
Verify checksums, the effective rule, ARM64 execution without pulling and
persistence after a supervised reboot.

The three same-path binds are `/var/run/docker.sock`, `/var/tmp/aqk-oci` and
`/dev/shm/aqk-oci`. Reserve both directories for the worker, owned by root
without group or other write permissions. For the volatile `/dev/shm/aqk-oci`
path, install the reviewed [tmpfiles rule](../tools/oci-worker/aqk-oci.conf)
as `/etc/tmpfiles.d/aqk-oci.conf` (root:root, 0644) during an authorized idle
window. First verify that `/dev/shm` is tmpfs, the destination is not a link,
there is no conflicting tmpfiles rule, and any existing directory is owned
by root and contains no active lab resources. Refuse unexpected state.
Apply only this rule using `sudo systemd-tmpfiles --create /etc/tmpfiles.d/aqk-oci.conf`.
Verify a real directory with root:root, mode 0700, and tmpfs backing. The
existing systemd-tmpfiles boot mechanism recreates it at normal startup;
confirm automatic recreation on the next ordinary boot. Do not restart
services, change the Energy Manager or request an extra reboot for this rule.
The preflight checks visibility with an offline ARM64 marker copy.
Keep the agent at one concurrent workflow initially. A nonblocking directory
lock rejects overlapping OCI builds. Budget four CPUs, 6 GiB of memory and
7 GiB including swap for Mandrel. Check disk headroom for both workspaces,
layouts, image loads and exports. Test the JVM and Native images sequentially.

## Supervised validation

- Run `python3 -B scripts/ci/test_aqk9_worker.py` and
  `python3 -B scripts/ci/test_aqk9_release.py` for offline checks. After
  installation, verify the fixed entrypoint rejects an unauthorized event
  without a socket or credentials. Confirm ARM64 execution and mount
  visibility with the preflight. Verify all ten PR checks and confirm the
  worker and publishers are skipped on the PR.
- Validate the authorized release tag and refuse another SHA, attempt, event or
  repository. Confirm PRs and main pushes skip both worker and publisher, with
  no Docker socket in PR/push steps or child containers and no credentials in
  the build plugin. Correlate logs by SHA, pipeline and attempt. Measure
  complete workflow duration from CI timestamps and sample
  CPU, memory and disk on the host for the corresponding containers.
  `AQK9_COMPILE_SECONDS`, optional `AQK9_COMPILER_PEAK_RSS`,
  `AQK9_VARIANT_SECONDS` and `AQK9_OCI_SECONDS` cover only parts of the run.
- Compare resources before and after success, forced failure and cancellation.
  Check temporary paths, `aqk9.build` and `aqk9.e2e` labels, container and
  network IDs, random image references and digests. Preserve unrelated
  services, images and caches. SIGTERM triggers cleanup. Hard kills, host
  loss or daemon errors require supervised inspection and removal of verified
  leftovers only. Never prune shared resources.
