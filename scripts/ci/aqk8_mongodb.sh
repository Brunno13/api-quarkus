#!/usr/bin/env bash
# CI only. Both steps derive their target from the same workflow, never from a fork's runtime settings.
set -euo pipefail
cd "$(dirname "$0")/../.."

fail() {
  echo "AQK8_MONGODB=FAIL ($1)" >&2
  exit 1
}

[[ ${CI_PIPELINE_NUMBER:-} =~ ^[1-9][0-9]{0,17}$ ]] || fail 'invalid pipeline number'
[[ ! -v MONGODB_URI && ! -v MONGODB_DATABASE && ! -v QUARKUS_MONGODB_CONNECTION_STRING &&
   ! -v QUARKUS_MONGODB_DATABASE && ! -e .env ]] || fail 'external MongoDB configuration'

export MONGODB_URI='mongodb://aqk-mongo:27017/?directConnection=true&serverSelectionTimeoutMS=3000'
export MONGODB_DATABASE="api_quarkus_it_ci_${CI_PIPELINE_NUMBER}"
export MONGOSH_DISABLE_TELEMETRY=1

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
    for migration in db/migrations/V001__users_email_unique.js db/migrations/V002__user_credentials.js; do
      "${shell[@]}" "$migration"
    done
    AQK_VERIFY_SCHEMA=after "${shell[@]}" scripts/ci/aqk8_mongodb_check.js
    echo "AQK8_MONGO_SCHEMA_ROUND_${pass}=PASS"
  done
}

case ${1:-} in
  prepare) prepare ;;
  test)
    java scripts/ci/AqkJUnitSummary.java --self-test
    # Only quality-coverage collects the API coverage report consumed by the gate.
    QUARKUS_JACOCO_REPORT=false bash ./gradlew clean mongoIntegrationTest \
      --no-build-cache --no-daemon --console=plain --max-workers=2
    java scripts/ci/AqkJUnitSummary.java build/test-results/mongoIntegrationTest AQK8_MONGO_
    ;;
  *) fail 'expected prepare or test' ;;
esac
