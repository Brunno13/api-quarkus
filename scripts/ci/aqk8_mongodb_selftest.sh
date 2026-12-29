#!/usr/bin/env bash
# Exercise the guard and the real XML reader without contacting a database.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
javac -d "$work" scripts/ci/AqkJUnitSummary.java

reject() {
  local expected=$1 output
  shift
  if output=$("$@" 2>&1) || [[ $output != *"$expected"* ]]; then
    echo "AQK8_MONGO_SELFTEST=FAIL (expected $expected)" >&2
    exit 1
  fi
}

guard=(bash scripts/ci/aqk8_mongodb.sh prepare)
reject 'invalid pipeline number' env CI_PIPELINE_NUMBER=invalid "${guard[@]}"
for mode in prepare-e2e http-e2e; do
  reject 'expected a main push or release tag' env CI_PIPELINE_NUMBER=123 CI_PIPELINE_EVENT=pull_request \
    CI_COMMIT_BRANCH=main CI_COMMIT_SHA="$(printf '%040d' 1)" bash scripts/ci/aqk8_mongodb.sh "$mode"
  reject 'expected a main push or release tag' env CI_PIPELINE_NUMBER=123 CI_PIPELINE_EVENT=push CI_COMMIT_BRANCH=other \
    CI_COMMIT_SHA="$(printf '%040d' 1)" bash scripts/ci/aqk8_mongodb.sh "$mode"
  for bad_ref in refs/heads/main refs/tags/v1.0.0-SNAPSHOT refs/tags/latest; do
    reject 'expected a main push or release tag' env CI_PIPELINE_NUMBER=123 CI_PIPELINE_EVENT=tag \
      CI_COMMIT_REF="$bad_ref" CI_COMMIT_SHA="$(printf '%040d' 1)" bash scripts/ci/aqk8_mongodb.sh "$mode"
  done
done
for key in MONGODB_DATABASE MONGODB_URI QUARKUS_MONGODB_DATABASE QUARKUS_MONGODB_CONNECTION_STRING; do
  reject 'external MongoDB configuration' env CI_PIPELINE_NUMBER=123 "$key=unexpected" "${guard[@]}"
done

suite() {
  local class="org.example.$1" size=$2
  {
    echo "<testsuite name='$class' tests='$size' failures='0' errors='0' skipped='0'>"
    for ((i=1; i<=size; i++)); do
      echo "<testcase classname='$class' name='case$i'/>"
    done
    echo '</testsuite>'
  } > "$work/TEST-$1.xml"
}

check=(java -cp "$work" AqkJUnitSummary "$work" AQK8_MONGO_)
reject 'no JUnit XML' "${check[@]}"
suite MongoUserRepositoryIntegrationTest 5
suite MongoUserCredentialRepositoryIntegrationTest 4
suite MongoInitialAdminBootstrapIntegrationTest 7
suite MongoInitialAdminBootstrapCdiIntegrationTest 2
suite MongoLoginAttemptRateLimiterIntegrationTest 9
reject 'missing MongoDB suite' "${check[@]}"
suite MongoAvatarChangeRateLimiterIntegrationTest 9
reject 'TEST_REPORT=FAIL' "${check[@]}"
suite MongoAvatarChangeRateLimiterIntegrationTest 10
reject 'missing MongoDB suite' "${check[@]}"
suite MongoAuthSessionRepositoryIntegrationTest 16
reject 'TEST_REPORT=FAIL' "${check[@]}"
suite MongoAuthSessionRepositoryIntegrationTest 17
reject 'missing MongoDB suite' "${check[@]}"
suite MongoSchemaMigrationRunnerIntegrationTest 7
reject 'TEST_REPORT=FAIL' "${check[@]}"
suite MongoSchemaMigrationRunnerIntegrationTest 8
reject 'missing MongoDB suite' "${check[@]}"
suite MongoFeatureCatalogIntegrationTest 2
reject 'TEST_REPORT=FAIL' "${check[@]}"
suite MongoFeatureCatalogIntegrationTest 3
reject 'missing MongoDB suite' "${check[@]}"
suite MongoI18nMessageRepositoryIntegrationTest 1
reject 'TEST_REPORT=FAIL' "${check[@]}"
suite MongoI18nMessageRepositoryIntegrationTest 2
"${check[@]}" >/dev/null

# A different suite cannot make up for a missing report or a partial run.
file="$work/TEST-MongoUserRepositoryIntegrationTest.xml"
suite ExtraIntegrationTest 5
mv "$file" "$work/original"
reject 'missing MongoDB suite' "${check[@]}"
suite MongoUserRepositoryIntegrationTest 4
reject 'TEST_REPORT=FAIL' "${check[@]}"
sed "s/skipped='0'/skipped='1'/" "$work/original" > "$file"
reject 'TEST_REPORT=FAIL' "${check[@]}"
sed '/case5/d' "$work/original" > "$file"
reject 'TEST_REPORT=FAIL' "${check[@]}"
sed 's/case5/case4/' "$work/original" > "$file"
reject 'TEST_REPORT=FAIL' "${check[@]}"
echo '<broken>' > "$file"
reject 'TEST_REPORT=FAIL' "${check[@]}"
mv "$work/original" "$file"
"${check[@]}" >/dev/null
echo 'AQK8_MONGO_SELFTEST=PASS'
