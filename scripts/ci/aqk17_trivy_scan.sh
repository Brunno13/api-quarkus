#!/bin/sh
# AQK-17: blocking HIGH/CRITICAL Gradle runtime vulnerabilities. Fail closed on
# scan errors, malformed/missing inventories and count mismatch. No raw reports.
set -eu

if [ ! -s gradle.lockfile ]; then
  echo 'AQK_17_TRIVY_GATE=FAIL (gradle.lockfile missing)' >&2
  exit 1
fi

if [ ! -s tools/template-identity/gradle.lockfile ]; then
  echo 'AQK_17_TRIVY_GATE=FAIL (identity tool gradle.lockfile missing)' >&2
  exit 1
fi

if [ ! -x .aqk17-bin/trivy ]; then
  echo 'AQK_17_TRIVY_GATE=FAIL (verified Trivy binary missing)' >&2
  exit 1
fi

python3 scripts/ci/aqk17_trivy_gate.py --self-test

umask 077
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT HUP INT TERM

root="$(pwd -P)"

# Each invocation retains the existing one-lockfile gate contract. Do not
# aggregate counts across projects or exclude either project's runtime inventory.
scan_project() (
  project="$1"
  report="$2"
  shift 2
  cd "$project"
  "$root/.aqk17-bin/trivy" fs \
    --scanners vuln \
    --list-all-pkgs \
    --format json \
    --output "$report" \
    --skip-dirs build \
    --skip-dirs .git \
    --skip-dirs .aqk17-bin \
    "$@" \
    --exit-code 0 \
    .

  echo 'AQK_17_TRIVY_SCAN_EXECUTION=PASS'
  python3 "$root/scripts/ci/aqk17_trivy_gate.py" "$report"
)

echo '===== API GRADLE RUNTIME INVENTORY ====='
scan_project "$root" "$tmp_dir/api.json" --skip-dirs tools/template-identity
echo 'AQK7_TRIVY_API_GATE=PASS'

echo '===== TEMPLATE IDENTITY GRADLE RUNTIME INVENTORY ====='
scan_project "$root/tools/template-identity" "$tmp_dir/identity.json"
echo 'AQK7_TRIVY_IDENTITY_GATE=PASS'
echo 'AQK7_TRIVY_BOTH_PROJECTS=PASS'
