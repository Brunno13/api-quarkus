# JVM package publication

The repository runs offline publication tests in `build-jvm` on pull requests
and enables candidate retention on protected main pushes. Stable promotion is
not enabled. The optional [promotion patch](enable-jvm-publication.patch) is
an installation template, not a ready-to-run release configuration.

### Current installation model

Candidate retention uses an administrator-installed local publisher image with
`pull: false` and the existing package-writing secret `gitea_registry_token`.
The image must contain the reviewed publisher and a separately installed policy.
Do not execute checkout commands in the publisher step or mount the Docker
socket. Verify the exact local image ID and publisher/policy hashes at installation.
A local image tag is not an immutable registry digest.

This is an explicitly accepted administrative-trust model, not independent
credential isolation. Require protected main merges, human review, protected
release tags and an administrator-controlled webhook reference filter. Do not
allow publication secrets in pull requests. A webhook filter does not cover
other repositories, API triggers or pipeline restarts; an unrestricted global
package writer may affect other packages belonging to the same owner. Workflow
conditions and a separate image do not establish a security boundary against
someone who controls CI configuration. Stronger external enforcement and
credential isolation remain separate infrastructure work. Do not treat this
model as suitable for untrusted contributors or shared runners without review.

Forks must configure their own publisher image and policy, runner and secret,
or remove the retention step before enabling CI. Never copy credentials or
private installation details into Git.

## Target trust boundary for stronger isolation and stable promotion

Install the reviewed [publisher](../scripts/ci/aqk8_release.py) independently of
the checkout on an isolated publisher runtime. Use Python 3.11 or later with
the fixed entrypoint `python3 -I /opt/aqk/aqk8_release.py`. The entrypoint and
`/opt/aqk/publisher.json` must be read-only and outside the shared workspace.
Keep the working directory at the checked-out workspace root. Never let
pipeline settings choose a file to execute, an origin, an owner or a policy.
The plugin needs no Docker socket, host volumes or elevated privileges.

Example installation policy for a public user and repository on a private network

```json
{
  "gitea": "https://forge.example.invalid",
  "woodpecker": "https://ci.example.invalid",
  "repository": "owner/catalog",
  "repoId": 8,
  "service": "catalog-api",
  "tagCreators": ["maintainer"]
}
```

Use the numeric Woodpecker repository ID and the exact Gitea full name.
Both API origins must use HTTPS. Public reads of pipeline metadata, step
logs, repository identity, commit statuses, packages and owner visibility
must work from this installation. Check certificate trust and clock sync.
Private forks need a separate read policy before enabling publication.

The following stricter installation requirements remain the target for independent
isolation. Stable promotion is deliberately disabled pending separate review of
its credential and tag-policy access. Do not apply the optional patch as-is.

1. Confirm all ten PR checks are required on the protected `main`. Configure a
   single [protected tag rule](https://docs.gitea.com/usage/access-control/protected-tags/)
   for `v*` with the exact allowed user list and no teams. The publisher rejects
   additional or ambiguous rules, edits after the trigger and unauthorized senders.
   Never remove unrelated protections to enable this example. Adapt and review
   the policy first if your repository uses multiple rules.
2. Install two immutable plugin identities, one per operation. Pin both on the
   runner and in the [Woodpecker secret filters](https://woodpecker-ci.org/docs/usage/secrets/).
   Match the exact repository, event and plugin. Enforce the source ref and
   reviewed configuration outside the checkout. Prevent overrides of commands,
   entrypoints, environment, mounts, plugin identity and runner selection.
   Do not enable the patch if the installation cannot enforce these restrictions.
3. Scope `aqk_retention_only` to the retention plugin on protected main pushes.
   Scope `aqk_release_only` and the read-only `aqk_tag_policy_read` to the
   promotion plugin on protected tags. The first two use Gitea package write
   access for the configured owner. The third reads repository tag protection.
   Separate package names under a single owner do not isolate write access.
   Enforce destination restrictions in the trusted plugin or gateway. Revoke
   any unrestricted writer available to arbitrary checkout code before activation.
   Audit organization and global secrets too. Never copy a registry token into Git.
4. Run `git apply --check docs/enable-jvm-publication.patch` on a disposable
   branch. Review the existing retention configuration against the target
   isolation policy, replace the promotion placeholder with the reviewed
   immutable reference, and validate the resulting configuration and filters.
   Confirm that PRs, ordinary branch pushes and unauthorized tags cannot obtain
   the release credential. A YAML event filter alone cannot provide this proof.
   Keep activation and creation of the first release tag separately authorized.

## Events and evidence

The release-tag row describes the planned promotion operation, not an active workflow.

| Event | Operation |
| --- | --- |
| PR to main | Test the build, extraction, log guards and publication rules offline. No package credentials. |
| Push to main | Build once, run the extracted candidate in production mode and retain it after HTTP success. The other checks may still be running. |
| Protected release tag | Wake the runner, retrieve the approved producer and promote the retained bytes. Skip compilation, tests and MongoDB setup on this event. |

An archive contains the complete `quarkus-app/` tree. The extraction fingerprint
is SHA-256 over sorted ASCII lines of the form `<sha256>  quarkus-app/<path>`
with a final LF per file. The Java harness checks the file set, directory
layout, links and bytes against the original build tree as well as the manifest
before startup and before writing evidence. Changing the extraction and its
manifest together cannot authorize a different tree while the build tree is intact.
The trusted publisher independently hashes the regular files inside the archive
without extracting them, rejecting invalid paths, duplicates and inventory drift.

The [Generic Packages registry](https://docs.gitea.com/usage/packages/generic/)
stores three files per version. The archive and checksum come from the build.
The retained JSON is the exact successful HTTP evidence, including the original
manifest fields and `httpE2e` set to `passed`. Only the workspace has the
separate pre-test manifest. Each file is limited to 128 MiB.

| Package | Version |
| --- | --- |
| `<service>-candidate` | `<full-commit-sha>.<pipeline-number>.<rerun-count>` |
| `<service>` | Stable project version, for example `1.2.3` for tag `v1.2.3` |

Retention accepts stable and snapshot project versions. Promotion requires a
stable numeric version and the exact protected main tip. Candidates are eligible
for seven days from the producer's successful E2E step. Expiry prevents promotion
and does not delete packages. Plan storage and cleanup separately.

The publisher resolves the push from Gitea's latest push summary and verifies
all ten status links and timestamps against the corresponding Woodpecker
workflows. It checks each workflow's result, the producer attempt, the exact
build and test step logs and the hashes of the archive, canonical inventory and
HTTP evidence. Both logs must agree on archive and inventory, the producer log
must name the expected archive, and the evidence and actual archive contents
must match the recorded inventory. Older proof lines without the inventory
are ineligible; a new approved producing run is required. The producer must have finished before the tag pipeline was created. A newer
attempt cannot borrow an older attempt's package. PR results never qualify.
Keep the producer logs available for at least the entire eligibility period.

## Recovery

The plugin compares all existing files before writing, rechecks authorization
before each upload and writes the evidence last. Only an explicit 404 permits
creation. Each file must match on anonymous download, including after a 409.
No delete, overwrite, rebuild, fallback to older candidates or automatic tag
movement is supported. The three writes are not atomic.

After an interrupted release, inspect all three files. Retry the same protected
tag operation only while the same producer is eligible. Identical files are
reused. If content differs, stop and investigate the writer and provenance.
For a failed retention attempt, rerun the approved main pipeline and verify
the new attempt and its checks before creating a tag. Never reuse a stale tag
event for a later producer. Keep package and log data out of failure reports.

Run `python3 -B scripts/ci/test_aqk8_release.py` for the offline registry and
policy tests. Real secret filters, protected tag delivery, registry permissions
and download verification require a separately authorized installation test.
