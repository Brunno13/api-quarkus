# ARM64 image publication

The [build workflow](../.woodpecker/build-jvm.yml) keeps the existing ten
push workflows and ten PR checks. A push to protected main prepares, tests
and retains the [JVM package](jvm-publication.md) and two Linux ARM64 images.
Failure of either variant fails `build-jvm` and blocks promotion. A protected
release tag reuses all three retained artifacts. PRs run offline tests only
for this publication path.

## Session migration and trusted inputs

Before the main push, coordinate installation of the reviewed worker and lab scripts
with the operator. Include all entries in `aqk9_worker.py`'s `ASSETS`, including V003 and its adjacent `auth_session_indexes.js` module,
the schema validator and both Java probes. The worker compares the files byte for
byte. Run V001 through V003 twice in each disposable lab. The session probe runs
during the key switch, after the primary origin quota test.

## Registry contract

Configure a public Gitea user, repository and package destination with
verified HTTPS, public reads and one serialized administrative writer.
Use the [Gitea Container Registry](https://docs.gitea.com/usage/packages/container/)
and the [OCI Distribution API](https://github.com/opencontainers/distribution-spec/blob/main/spec.md).
Use lowercase owner and image names. Set `imageName`, `serviceName` and
`projectVersion` in [the fork identity](../template/identity.json).

| Artifact | Candidate | Stable |
| --- | --- | --- |
| JVM image | `<owner>/<imageName>-jvm:<sha>.<pipeline>.<reruns>` | `<owner>/<imageName>-jvm:<version>` |
| Native image | `<owner>/<imageName>-native:<sha>.<pipeline>.<reruns>` | `<owner>/<imageName>-native:<version>` |

Use the full Git SHA and numeric pipeline number and rerun count. The stable
tag omits the Git tag's leading `v`. Never publish a floating tag. The local
OCI layout index must select exactly one ARM64 image manifest. Only that
manifest is published. Reject multi-platform indexes, attestations, external
blob URLs and unsupported layer formats in this path.

The [worker](../scripts/ci/aqk9_build.py) records the config and manifest
digests and the Native executable or JVM inventory SHA-256. Config labels
include the revision, version, service, variant, producer, runtime base digest,
payload hash and Native builder digest where applicable. The pinned base
references are the upstream image digests used by the Dockerfiles. Review
[the digest constants](../scripts/ci/aqk9_oci.py), both Dockerfiles and the
Mandrel workflow reference together on any update.

## Provisioning before the first main push

Two local plugin images require separate administrator installation. The names
below are installation references. Verify the installed image IDs, file hashes,
runner configuration and secret filters independently before merging. Keep
`pull: false`. A missing plugin must fail the run. Never substitute the
previous JVM-only publisher on either event.

1. Review the [administrative trust model](oci-runner.md) and the three
   host mounts declared in `build-jvm`. Supervise runs and keep the worker
   free of publication credentials. Verify the PR skips both local plugins.
2. On the existing Linux build host, install the reviewed
   [fixed worker](../tools/oci-worker/Dockerfile) as `aqk-oci-worker:2.20`.
   Reuse the local Docker engine, Buildx, images, caches and agent.
   Only the administrative push step may receive the socket. Keep the
   checkout, Gradle, compiler, test containers and publisher off that socket.
   See the [runner guide](oci-runner.md) for the installation inputs,
   serialization, resource measurements and cleanup requirements.
3. Install `aqk-release-publisher:2.20` separately. Copy reviewed
   `aqk8_release.py`, `aqk9_release.py`, `aqk9_registry.py` and `aqk9_oci.py`
   into read-only `/opt/aqk/` beside `publisher.json`. Use the fixed entrypoint
   `python3 -I -B /opt/aqk/aqk8_release.py`. Provide no Docker access, checkout
   commands or configurable entrypoint. Retain the event, secret, origin,
   owner, protected-branch and protected-tag controls in the JVM guide.
   Update the tag policy reader's image filter for the new trusted image.
   Reserve enough memory for verifying the complete JVM archive and individual
   OCI blobs (maximum 512 MiB per layer). Check reverse proxy upload limits.

### Publisher build context

Use a separate empty directory. Copy the reviewed
[Dockerfile](../tools/oci-publisher/Dockerfile), the four modules above with LF
line endings and an administrator-prepared `publisher.json` into that directory.
Keep the policy outside Git. Exclude credentials, the checkout and acceptance
data from this build. Verify the local Python base image ID before building.
Run the following in the isolated context on the installation host.

```bash
docker build --network=none --pull=false --provenance=false -q .
```

Check the returned image ID before assigning an unused installation tag.
Inspect the fixed entrypoint, compare SHA-256 for all five installed files
against the approved inputs and check mode 0444. Check directory traversal
with a read-only root filesystem and all Linux capabilities dropped. Run the
entrypoint with network disabled, no credentials, `CI_PIPELINE_EVENT=pull_request` and the
configured `CI_REPO`. Require exit 1 and `invalid credential boundary`.
Keep the former image available for existing workflows. The new image
alone cannot promote a release without the separate acceptance file.

## Physical acceptance and release

After a successful push, verify all ten results for the same attempt and
read each manifest by candidate tag and digest. Obtain explicit approval
before accessing the physical host and running the acceptance test. Check
the hardware, OS, kernel, Docker versions, available resources and service
health read-only. Confirm native AArch64 execution without emulation.

Pull the candidates by digest and compare their manifests, config IDs and
application hashes with the approved producer evidence. Run the variants
one at a time with unique names and explicit CPU and memory limits. Use
prebuilt probes. Keep Gradle, Mandrel, Buildx and compilation off this host.
The build lab runner compiles Java probes and is unsuitable for this step.
Use a fresh internal bridge network, ephemeral keys and a disposable MongoDB
per run. Do not attach existing volumes, networks, secrets or production
databases. Publish no ports. Leave production services, stacks, node labels,
Docker settings, firewall and host configuration untouched.

Check readiness, login, authorization, rate limiting, controlled failure and
recovery. Record elapsed time to readiness, memory use, resource limits and
concurrent host load for each variant. Treat these as observations on a shared
system. Stop on service degradation. Remove only verified test resources by
owner and ID, check for leftovers and compare service health with the initial
inventory. Record any interrupted or incomplete check outside the checkout.
Acceptance grants no permission to deploy. Deployment requires separate
human approval and the stable release digest.

An authorized maintainer records the following exact object in the
publisher's read-only `/opt/aqk/arm64-acceptance.json` before the human tag
event. Replace the example values with observed results. Use Unix seconds
between the end of the successful producer and the creation of the tag
pipeline. The publisher trusts administrative installation of this file.
It cannot independently measure the hardware.

```json
{
  "repository": "owner/catalog",
  "image": "catalog-api",
  "version": "1.1.0",
  "candidate": "<full-sha>.42.0",
  "platform": "linux/arm64",
  "hardware": "physical",
  "manifests": {
    "jvm": "sha256:<jvm-manifest-hash>",
    "native": "sha256:<native-manifest-hash>"
  },
  "acceptedBy": "maintainer",
  "acceptedAt": 1780000000
}
```

Require a stable numeric version greater than the installed
`lastStableVersion`. Keep the floor at the last completed release while
recovering a partial publication. Advance it only after confirming all
three deliveries. The producer's HTTP and image evidence expires after
seven days. A new attempt requires fresh evidence and physical acceptance.

## Recovery and limitations

The plugin preflights the package and both image destinations before writing.
It uploads missing blobs on push, checks anonymous downloads, rechecks tags
and writes the exact approved manifest bytes. Tag promotion reads candidates
from the registry and requires matching producer logs and physical approval.
It reuses existing blobs. Verify each image by both tag and digest and compare
the three Generic Package files. Keep the producer logs and retain the previous
approved digests for recovery.

The writes are separate operations. Registry tag reads and writes can race.
Enforce a single writer outside CI and exclude concurrent manual writes.
When interrupted, inspect all destinations. Retry only the same authorized
operation while the producer remains eligible. Identical bytes can be reused.
Stop on any conflict, lost evidence or changed digest. Never overwrite or
delete a conflicting tag. For recovery, select a previously accepted pair by
digest and its corresponding JVM package. Deployments are handled separately.

Run `python3 -B scripts/ci/test_aqk9_release.py` from the repository root.
The suite simulates the registry, worker failure and release decisions.
Validate actual worker provisioning, secret filters, registry behavior,
workflow duration, cancellation and hardware separately.
