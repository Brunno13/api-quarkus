# Template identity

The standalone Kotlin/JVM build validates [the public identity manifest](../../template/identity.json)
and compares it with the repository without starting the application.
Use Java 21 and the repository's Gradle Wrapper from the repository root.
No MongoDB connection, application credentials or Quarkus startup are required.
The first build may need network access to resolve Gradle dependencies.

```powershell
.\gradlew.bat -p tools/template-identity validateIdentity
.\gradlew.bat -p tools/template-identity run --args="--check"
.\gradlew.bat -p tools/template-identity clean spotlessKotlinCheck check
```

On Linux and macOS, use `./gradlew`. Use `validateIdentity` for the manifest
alone. Use `checkIdentity` or `run --args="--check"` for the full comparison.
The tool's `check` includes both tasks, tests, Spotless and Detekt.
Run the API's root build separately.

## Preview a fork

Leave `template/identity.json` unchanged. Supply a second public manifest
such as [catalog.json](../../template/catalog.json) to preview a new identity.
Use a direct child of `template/` with an alphanumeric name, optional internal
hyphens or underscores, and the `.json` extension. Both paths are relative to
the repository root. Keep private files out of this directory.

```powershell
.\gradlew.bat -p tools/template-identity run --args="--check --target template/catalog.json"
```

The supplied example differs from the starter, so Gradle reports a **failed
task** by design. Read the tool output above Gradle's summary. The JVM process
uses the following codes. The Wrapper itself may return a single nonzero code
for both kinds of failure.

| JVM exit | Output | Meaning |
|---|---|---|
| 0 | `Project identity matches the manifest.` | Current project is consistent and no changes are needed. |
| 1 | `DRIFT` | An expected setting, path or declaration is missing, ambiguous or inconsistent. Resolve this before previewing changes. |
| 1 | `UPDATE` or `MOVE` | The proposed identity would change the listed fields or move the listed source files. |
| 0 | `Applied project identity` | The tool wrote the requested changes and verified the result. |
| 2 | `INVALID` | Invalid arguments, unsafe input, inconsistent plan or file operation failure. |

Reports use field names and repository-relative paths. They omit values
from the files. A preview describes affected files only and does not guarantee
that a future write will succeed.

## Apply a fork

Start in a clean, disposable checkout with no concurrent edits or builds.
Review the preview first. Keep a recoverable copy of any local work.
Run these commands **only in the fork**.

```powershell
.\gradlew.bat -p tools/template-identity run --args="--apply --target template/catalog.json"
.\gradlew.bat -p tools/template-identity run --args="--check"
.\gradlew.bat -p tools/template-identity run --args="--apply --target template/catalog.json"
git status --short
git diff --check
```

The tool checks the source, validates destinations and checks the proposed
project in memory. An occupied destination or a conflicting setting stops
the operation. The tool stages changed files in a temporary `.identity-*`
directory at the root. It moves Kotlin files individually, leaves unrelated
files and empty source directories in place, updates `template/identity.json`
last and verifies the resulting project. The target stays intact. Repeating
the same request on a consistent fork skips staging and writing entirely.

On a handled write or verification failure the tool attempts to restore the
original files in reverse order. A process kill, power loss or concurrent
filesystem change can interrupt recovery. If a temporary directory remains,
preserve it, compare the working tree against your backup and restore affected
files before retrying. Do not commit that directory. Review untracked files
as well as the diff and run the fork's build and security checks separately.

## Manifest format

Use a single UTF-8 JSON object without a byte order mark, up to 16 KiB.
Provide every field below exactly once, as a string. Extra fields, duplicate
keys, surrounding whitespace in values and trailing JSON are rejected.
Values are limited to 128 UTF-16 code units unless a smaller limit is listed.

| Field | Intended use | Accepted format |
|---|---|---|
| `serviceName` | Gradle project name, Quarkus application name and local issuer default | Lowercase ASCII letters and digits with optional single hyphens between groups. Start with a letter. |
| `gradleGroup` | Gradle group | Segments separated by dots or hyphens. Each starts with a lowercase ASCII letter and continues with lowercase ASCII letters, digits or underscores. |
| `projectVersion` | Gradle artifact version | Three numeric components separated by dots, optionally followed by a hyphen and an alphanumeric qualifier such as `SNAPSHOT` or `rc.1`. Qualifier segments use dots or hyphens. |
| `basePackage` | Kotlin package and source directory tree | Dot-separated segments using the same character rules as group segments. Exclude Kotlin hard keywords, Windows device names and the roots `java` and `kotlin`. |
| `openApiTitle` | Display title of the HTTP API | Start with a Unicode letter or number. Additional characters can be letters, numbers, spaces, dots, underscores, parentheses and hyphens. |
| `openApiVersion` | HTTP contract version, independent of the artifact version | Same format as `projectVersion`. |
| `imageName` | Image name in container examples | Same format as `serviceName`. Leave registry, namespace and tag outside this field. |
| `databaseName` | Local MongoDB database default | Up to 63 lowercase ASCII letters, digits and underscores, starting with a letter. The names `admin`, `local` and `config` are reserved. The `api_quarkus_it_` prefix is reserved for isolated tests. |

The group and base package may differ. The default image name may also differ
from the service name. Production issuer and audience remain external via
`JWT_ISSUER` and `JWT_AUDIENCE`. Set database connection details, signing keys,
HMAC keys, origins, proxies and delivery credentials in each environment.
Never put secrets in a manifest. Format validation cannot determine whether
a syntactically valid public name was copied from a secret.

## Configure CI for the fork

The identity tool leaves runner configuration and the Gitea status endpoint
unchanged. Review these settings before enabling Woodpecker on a new repository.

1. In [the quality summary](../../scripts/ci/aqk5-quality-summary.py), set
   `BASE_URL` to the fork's Gitea server and `REPOSITORY` to its `owner/repo`.
   Confirm that the summary runner can read commit statuses there. Two forks
   can have the same commit SHA, so a successful lookup alone cannot verify
   the repository. Keep access credentials out of source control.
2. Review the [runner wake workflow](../../.woodpecker/security-wake-x86.yml),
   including its workspace and runner-specific commands. Replace those commands
   with an availability check for your own infrastructure. Match workflow
   labels, images, branch filters and dependencies to your runners and default
   branch. Provision fresh secrets for the fork.
3. The existing `quality-detekt` workflow runs the tool's Spotless and Detekt
   tasks; `quality-tests` runs its tests, `validateIdentity` and `checkIdentity`.
   The root Gradle `check` still covers the API only. For a complete local tool
   check, run `./gradlew -p tools/template-identity clean spotlessKotlinCheck check`.
   The CI script uses a 2 GiB Gradle heap, 1 GiB maximum metaspace, one worker
   and in-process Kotlin compilation for the tool. Keep `--apply` local
   and review its diff before committing.
4. On a test pull request, verify that the nine entries in `GATES` and the
   [summary workflow](../../.woodpecker/quality-summary.yml) agree, including
   `integration-mongodb` and `build-jvm`. Confirm that missing, pending or
   failed inputs prevent a passing summary. After validation, require all ten
   PR contexts in branch protection. Verify PR and push statuses separately
   against the fork's repository, event and exact commit SHA.

## Dependency locking and security scope

The tool has its own Gradle lockfile for `runtimeClasspath` and
`testRuntimeClasspath`. Keep it committed; do not copy or edit the API lockfile
for this purpose. When intentionally changing dependencies, regenerate the
lockfile with `./gradlew -p tools/template-identity dependencies --write-locks`,
review the diff and run the full tool check. The existing `security-trivy`
workflow scans the API and tool runtime lockfiles separately and blocks if
either inventory is invalid or has a HIGH/CRITICAL finding. Test and build
plugin dependencies are outside this runtime vulnerability gate.

The API's JaCoCo coverage and PMD CPD gates remain unchanged. The tool has its
own tests, Spotless, Detekt, and identity validation; tool-specific coverage
thresholds and duplication analysis are not enforced in this phase.

## Security checks after a package move

Run the architecture tests in the fork and inspect the test report for all
seven checks, including the required package check. The normal build covers
the JVM tests. MongoDB integration tests require a disposable database whose
name starts with `api_quarkus_it_`. This reserved prefix stays the same even
when the local database default changes.

For a fork retaining the starter's Git history, run the security workflow
from a clean checkout with full ancestry. Use the pinned Gitleaks version
and Python 3 in a POSIX shell. Keep scanner reports private and out of Git.

```sh
python3 scripts/ci/aqk15_gitleaks_gate.py --self-test
sh scripts/ci/aqk15_gitleaks_scan.sh
python3 scripts/ci/aqk15_gitleaks_gate.py
```

Only the two current test fingerprints follow the package move. The four
commit-bound fingerprints retain the reviewed paths and line numbers.
The gate checks the exact list and rejects unexpected entries. Review
any new finding on its own merits. Do not add directory or rule exclusions.
The scanner writes transient reports in `.aqk15-gitleaks-ci/`. Discard the
isolated workspace after review. Never include private environment files,
signing keys or local configuration in a fork or its build context.

## Scope

The checker reads the starter's literal Gradle assignments, Quarkus defaults,
external production JWT issuer and audience placeholders, selected entries in
`.env.example`, image examples, README paths and current Gitleaks paths. Historical
commit fingerprints remain under the Gitleaks gate's own checks.

It compares Kotlin declarations with paths under `main`, `test` and `native-test`,
checks project imports and verifies specific references in the bootstrap CLI,
ArchUnit, status endpoint and issuer test fixtures. The status endpoint reads
`quarkus.application.name` through CDI, so changing the service name alone
does not rewrite its Kotlin source.

When moving packages the tool orders changed, contiguous import blocks using
the starter's ktlint layout. Review custom imports, comments inside import
blocks and any new fully qualified references when adapting the starter.
Run `./gradlew clean spotlessKotlinCheck check quarkusBuild` from the fork
root and verify the packaged application before deployment. Keep the anchors in sync
when changing the structure of the starter. This comparison uses the repository's
source conventions and does not evaluate arbitrary Gradle scripts or compile a fork.

The checker leaves managed files unchanged. Gradle still writes its usual caches
and build outputs. The API build does not import the tool. The service name
`unexpected-issuer` conflicts with a negative JWT test and fails application.
