# ARM64 image publication

The [build workflow](../.woodpecker/build-jvm.yml) keeps the existing ten
push workflows and ten PR checks. Pull requests and pushes to protected `main`
validate the JVM fast-jar only (with disposable `http-e2e-prod` on `push`),
without building ARM64 images, mounting the Docker socket, or publishing
candidates. A protected release tag (`refs/tags/v*`) builds, validates in the
isolated QEMU E2E lab, and directly publishes the [JVM package](jvm-publication.md)
and both Linux ARM64 images automatically. Failure of either variant fails
`build-jvm` and blocks publication.

## Session migration and trusted inputs (AQK-25)

`aqk9_worker.py` separates **host-privileged / image-defining inputs** from
**isolated lab-only inputs**:

- **Pinned in `aqk-oci-worker:2.20` (`TRUSTED_ASSETS` + worker modules):**
  `aqk8_jvm.py`, `aqk8_release.py`, `aqk9_worker.py`, `aqk9_oci.py`,
  `aqk9_oci_e2e.py`, `aqk9_build.py`, `publisher.json`,
  `src/main/docker/Dockerfile.jvm` and `src/main/docker/Dockerfile.native-arm64`.
  The worker compares the two Dockerfiles byte for byte against `/opt/aqk/assets/`.
  Any change to these files requires a supervised offline rebuild on the build host.
- **Loaded from the authorized tag commit (`ISOLATED_ASSETS` + `db/migrations/V*.js`):**
  `scripts/ci/AqkHttpE2e.java`, `scripts/ci/AqkOciE2e.java`,
  `scripts/ci/aqk8_mongodb_check.js`, `db/migrations/auth_session_indexes.js` and
  all versioned migrations `db/migrations/V[0-9]{3}__*.js`.
- **Why this is safe (invariants that must never be weakened):**
  1. `aqk9_worker.py` only runs on a **protected `refs/tags/v*` tag** created by an
     authorized maintainer over a commit on **protected `main`** (human PR approval)
     with **10/10 passing push checks** verified via the Gitea and Woodpecker APIs.
  2. Every staged file is verified as a regular file inside the workspace (symlinks,
     hardlinks, path escapes and unexpected migration filenames are refused).
  3. Migrations and Java probes execute **exclusively inside disposable containers**
     (`mongo` and non-root `probe`) on an `--internal` Docker network with **no
     Docker socket** and **no publication credentials**.
  4. The worker image itself is **never** rebuilt or promoted by the CI pipeline.

Run all versioned migrations (`V001` through the latest `V*.js`) twice in each
disposable lab. The session probe runs during the key switch, after the primary
origin quota test.

## Registry contract

Configure a public Gitea user, repository and package destination with
verified HTTPS, public reads and one serialized administrative writer.
Use the [Gitea Container Registry](https://docs.gitea.com/usage/packages/container/)
and the [OCI Distribution API](https://github.com/opencontainers/distribution-spec/blob/main/spec.md).
Use lowercase owner and image names. Set `imageName`, `serviceName` and
`projectVersion` in [the fork identity](../template/identity.json).

| Artifact | Published stable tag |
| --- | --- |
| JVM image | `<owner>/<imageName>-jvm:<version>` |
| Native image | `<owner>/<imageName>-native:<version>` |

The stable tag omits the Git tag's leading `v`. Never publish a floating tag.
The local OCI layout index must select exactly one ARM64 image manifest. Only
that manifest is published. Reject multi-platform indexes, attestations,
external blob URLs and unsupported layer formats in this path.

The [worker](../scripts/ci/aqk9_build.py) records the config and manifest
digests and the Native executable or JVM inventory SHA-256. Config labels
include the revision, version, service, variant, producer, runtime base digest,
payload hash and Native builder digest where applicable. The pinned base
references are the upstream image digests used by the Dockerfiles. Review
[the digest constants](../scripts/ci/aqk9_oci.py), both Dockerfiles and the
Mandrel workflow reference together on any update.

## Provisioning before the first release tag

Two local plugin images require separate administrator installation. The names
below are installation references. Verify the installed image IDs, file hashes,
runner configuration and secret filters independently before merging. Keep
`pull: false`. A missing plugin must fail the run. Never substitute an older
publisher.

1. Review the [administrative trust model](oci-runner.md) and the three
   host mounts declared in `build-jvm`. Supervise runs and keep the worker
   free of publication credentials. Verify PRs and `main` pushes skip both
   local plugins.
2. On the existing Linux build host, install the reviewed
   [fixed worker](../tools/oci-worker/Dockerfile) as `aqk-oci-worker:2.20`.
   Reuse the local Docker engine, Buildx, images, caches and agent.
   Only the administrative tag step may receive the socket. Keep the
   checkout, Gradle, compiler, test containers and publisher off that socket.
   See the [runner guide](oci-runner.md) for the installation inputs,
   serialization, resource measurements and cleanup requirements.
3. Install `aqk-release-publisher:2.20` separately. Copy reviewed
   `aqk8_release.py`, `aqk9_release.py`, `aqk9_registry.py` and `aqk9_oci.py`
   into read-only `/opt/aqk/` beside `publisher.json`. Use the fixed entrypoint
   `python3 -I -B /opt/aqk/aqk8_release.py`. Provide no Docker access, checkout
   commands or configurable entrypoint. Retain the event, secret, origin,
   owner, protected-branch and protected-tag controls in the JVM guide.
   When adopting this workflow, update `gitea_registry_token` in Woodpecker to
   remove `push` from its event filter (keep `tag` and `aqk-release-publisher:2.20`
   only; tracked as an adoption step for the end of AQK-20).
   No static `lastStableVersion` or `/opt/aqk/arm64-acceptance.json` is
   required. The publisher checks existing Git `v*` tags and OCI registry
   tags read-only to block downgrades while allowing idempotent reruns and
   partial recovery.
   Reserve enough memory for verifying the complete JVM archive and individual
   OCI blobs (maximum 512 MiB per layer). Check reverse proxy upload limits.

### Publisher build context

Use a separate empty directory. Copy the reviewed
[Dockerfile](../tools/oci-publisher/Dockerfile), the four modules above with LF
line endings and an administrator-prepared `publisher.json` into that directory.
Keep the policy outside Git. Exclude credentials and the checkout from this
build. Verify the local Python base image ID before building.
Run the following in the isolated context on the installation host.

```bash
docker build --network=none --pull=false --provenance=false -q .
```

Check the returned image ID before assigning an unused installation tag.
Inspect the fixed entrypoint, compare SHA-256 for all five installed files
against the approved inputs and check mode 0444. Check directory traversal
with a read-only root filesystem and all Linux capabilities dropped. Run the
entrypoint with network disabled, no credentials, `CI_PIPELINE_EVENT=push` (and
`pull_request`) and the configured `CI_REPO`. Require exit 1 and
`invalid credential boundary`.

## Automatic release publication and Portainer output

After a protected `v*` tag triggers the workflow on the protected `main` tip
(with 10/10 push checks already approved for that commit), the pipeline builds
the fast-jar, runs `http-e2e-prod`, compiles Mandrel Native ARM64, packages and
tests both JVM and Native ARM64 images in the isolated QEMU E2E lab, and
invokes `publish-release` to upload all three deliverables automatically.

After verifying both OCI tags/digests and all three Generic Package files, the
publisher prints a ready-to-paste Portainer stack block derived from the fork's
configured registry host, owner and `imageName`:

```text
AQK9_PUBLISHED=jvm MANIFEST=sha256:<jvm-manifest-hash>
AQK9_PUBLISHED=native MANIFEST=sha256:<native-manifest-hash>
===== AQK20 RELEASE v<version> (PORTAINER) =====
image: <registry>/<owner>/<imageName>-native@sha256:<native-manifest-hash>
# JVM alternative: image: <registry>/<owner>/<imageName>-jvm@sha256:<jvm-manifest-hash>
# Generic JVM SHA256: <archive-sha256>
===============================================
```

Deployment stays a separate manual action: copy the printed `image:` line into
your stack definition and verify runtime health after rollout.

### Gitea/GitHub Releases, GitHub push-mirror and Gotify notifications (AQK-27)

On protected `refs/tags/v*` pipelines, separate post-publication steps run on
`python:3.13-bookworm` (`pull: false`, without modifying `aqk-oci-worker:2.20`
or `aqk-release-publisher:2.20` and without exposing their tokens to PRs, `main`
pushes, the worker or the registry publisher):

- **Gotify notifications (`scripts/ci/aqk27_notify_gotify.py`):** best-effort
  notifications using `gotify_token` via the `X-Gotify-Key` header (never in the
  URL query string), with the standardized `started` (yellow), `finished`
  (green) and `failed` (red) trigger phrases.
- **Gitea Release (`gitea-release`):** uses `gitea_token` to create or update
  the idempotent Gitea Release for `v<version>`, attaching the three verified
  Generic JVM files (`api-quarkus-<version>-jvm.tar.gz`, `.sha256`, `.json`) and
  recording the digests and Portainer reference for `api-quarkus`,
  `api-quarkus-native` and `api-quarkus-jvm`.
- **GitHub push-mirror and Release (`github-mirror`, `github-release`):** uses
  `github_token` (only on `tag` events) to push `main` (fast-forward, ephemeral
  in-memory auth header) and `v<version>`, then creates or updates the public
  GitHub Release with the changelog, the three attached JVM files and the
  digests of all three packages — omitting the private forge hostname.

Forks without `gotify_token`, `gitea_token` or `github_token` skip these
optional steps cleanly. Forks that enable `github_token` or `gotify_token`
should set `GITHUB_REPO` in `.woodpecker/build-jvm.yml` and `GOTIFY_URL` to
their own infrastructure endpoints.

### Optional physical ARM64 acceptance

Physical ARM64 validation on target hardware is no longer a blocking gate for
routine releases. Run it on demand after upgrades to Mandrel, runtime base
images or major Quarkus versions: pull the published digests, run one variant
at a time in an isolated bridge network with ephemeral keys and disposable
MongoDB (no published ports, no production mounts), check readiness, login,
RBAC, rate limiting, rotation and connectivity recovery, and remove only
verified test resources.

## Recovery and limitations

The plugin preflights the Generic Package and both OCI destinations before any
upload. It checks Git `v*` tags and both OCI repositories' `tags/list` (treating
`NAME_UNKNOWN` as empty on a new fork) to refuse downgrades while permitting
idempotent retries of identical bytes. Transient network timeouts and HTTP
500/502/503/504 responses are retried up to three attempts with backoff inside
the same run (blob uploads open a fresh upload session after checking `HEAD`).
Non-transient errors fail closed immediately.
Missing blobs are uploaded, manifests are written with the exact verified bytes,
and every artifact is read back anonymously by both tag and digest.

The writes are separate operations. Registry tag reads and writes can race.
Enforce a single writer outside CI and exclude concurrent manual writes.
Re-executing publication with the exact same bytes is idempotent. However, a
full Woodpecker rerun of a tag pipeline increments `CI_PIPELINE_RERUNS`,
producing different `aqk.reruns`, `pipelineReruns` and build timestamps (and
therefore different digests). If a partial failure persists beyond in-process
retries and the original workspace bytes are gone, preserve the immutable
artifacts already published and release a new patch version (`vX.Y.(Z+1)`).
Never overwrite or delete a conflicting tag. For runtime rollback, select a
previously published pair by digest and its corresponding JVM package.
Deployments are handled separately.

Run `python3 -B scripts/ci/test_aqk9_release.py` from the repository root.
The suite simulates the registry, worker failure, dynamic version floor,
Portainer log output and release decisions. Validate actual worker
provisioning, secret filters, registry behavior, workflow duration,
cancellation and optional hardware acceptance separately.
