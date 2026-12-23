#!/usr/bin/env bash
# CI only. Both steps derive their target from the same workflow, never from a fork's runtime settings.
set -euo pipefail
cd "$(dirname "$0")/../.."

fail() {
  echo "AQK8_MONGODB=FAIL ($1)" >&2
  exit 1
}

[[ ${CI_PIPELINE_NUMBER:-} =~ ^[1-9][0-9]{0,17}$ ]] || fail 'invalid pipeline number'
[[ -z ${MONGODB_URI+x} && -z ${MONGODB_DATABASE+x} &&
   -z ${QUARKUS_MONGODB_CONNECTION_STRING+x} && -z ${QUARKUS_MONGODB_DATABASE+x} && ! -e .env ]] || fail 'external MongoDB configuration'

export MONGODB_URI='mongodb://aqk-mongo:27017/?directConnection=true&serverSelectionTimeoutMS=3000'
export MONGODB_DATABASE="api_quarkus_it_ci_${CI_PIPELINE_NUMBER}"
export MONGOSH_DISABLE_TELEMETRY=1

if [[ ${1:-} == prepare-e2e || ${1:-} == http-e2e ]]; then
  [[ ${CI_COMMIT_SHA:-} =~ ^[a-f0-9]{40}$ ]] || fail 'invalid commit SHA'
  if [[ ${CI_PIPELINE_EVENT:-} == push && ${CI_COMMIT_BRANCH:-} == main ]]; then
    :
  elif [[ ${CI_PIPELINE_EVENT:-} == tag && ${CI_COMMIT_REF:-} =~ ^refs/tags/v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
    :
  else
    fail 'expected a main push or release tag'
  fi
  export MONGODB_DATABASE="api_quarkus_it_e2e_${CI_PIPELINE_NUMBER}"
  export AQK_HTTP_E2E=1
fi

prepare() {
  local ready=false pass migration
  for ((attempt=1; attempt<=10; attempt++)); do
    if timeout --kill-after=2s 6s mongosh --norc --nodb --quiet --eval \
      'if (connect(process.env.MONGODB_URI).runCommand({ping: 1}).ok !== 1) quit(1)' >/dev/null 2>&1; then
      ready=true
      break
    fi
    sleep 1
  done
  [[ $ready == true ]] || fail 'service readiness timeout'
  echo 'AQK8_MONGO_READY=PASS'
  local -a shell=(timeout --kill-after=2s 30s mongosh --norc --nodb --quiet --file)
  AQK_VERIFY_SCHEMA=before "${shell[@]}" scripts/ci/aqk8_mongodb_check.js
  for pass in 1 2; do
    for migration in db/migrations/V001__users_email_unique.js db/migrations/V002__user_credentials.js db/migrations/V003__auth_sessions.js db/migrations/V004__auth_sessions_user_index.js; do
      "${shell[@]}" "$migration"
    done
    AQK_VERIFY_SCHEMA=after "${shell[@]}" scripts/ci/aqk8_mongodb_check.js
    echo "AQK8_MONGO_SCHEMA_ROUND_${pass}=PASS"
  done
}

case ${1:-} in
  prepare|prepare-e2e) prepare ;;
  http-e2e)
    umask 077
    work=$(mktemp -d /tmp/aqk-http.XXXXXXXX)
    trap 'rm -rf -- "$work"' EXIT
    # Never load harness dependencies from the extraction before its integrity check.
    timeout --kill-after=10s 180s java -cp 'build/quarkus-app/lib/boot/*:build/quarkus-app/lib/main/*' \
      scripts/ci/AqkHttpE2e.java "$work"
    ;;
  test)
    java scripts/ci/AqkJUnitSummary.java --self-test
    # Only quality-coverage collects the API coverage report consumed by the gate.
    QUARKUS_JACOCO_REPORT=false bash ./gradlew clean mongoIntegrationTest \
      --no-build-cache --no-daemon --console=plain --max-workers=2
    java scripts/ci/AqkJUnitSummary.java build/test-results/mongoIntegrationTest AQK8_MONGO_
    ;;
  *) fail 'expected prepare, test, prepare-e2e or http-e2e' ;;
esac
