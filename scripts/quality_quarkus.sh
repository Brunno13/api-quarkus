#!/usr/bin/env bash
# AQK-5: reproducible Gradle checks, one result per Woodpecker workflow.
# Usage: bash scripts/quality_quarkus.sh detekt|tests|coverage|all
set -Eeuo pipefail

MODE="${1:-all}"
case "$MODE" in
  detekt|tests|coverage|all) ;;
  *) echo 'AQK_5_GATE=FAIL (unknown mode)' >&2; exit 2 ;;
esac

finish() {
  local rc=$?
  local result=PASS
  if (( rc != 0 )); then result=FAIL; fi
  echo "AQK_5_${MODE^^}_SUMMARY=${result} EXIT_CODE=${rc}"
}
trap finish EXIT

cd "$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ ! -f gradle/wrapper/gradle-wrapper.jar || ! -f gradlew ]]; then
  echo 'GRADLE_WRAPPER=FAIL (files missing)' >&2
  exit 1
fi
if [[ ! -s config/detekt/baseline.xml ]]; then
  echo 'DETEKT_BASELINE=FAIL (versioned file missing)' >&2
  exit 1
fi

java -version
gradle_args=(--no-daemon --console=plain --max-workers=2)

# The tool is a separate Gradle build, with no Quarkus runtime dependency.
# Reuse the memory settings validated on the disposable AQK-7 fork.
identity_gradle_args=(--no-daemon --console=plain --no-parallel --max-workers=1
  '-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8 -XX:-HeapDumpOnOutOfMemoryError'
  '-Pkotlin.compiler.execution.strategy=in-process')

identity_gradle() {
  bash ./gradlew -p tools/template-identity "$@" "${identity_gradle_args[@]}"
}

test_summary() {
  local report_dir="${1:-build/test-results/test}" prefix="${2:-}"
  local files=0 total=0 failures=0 errors=0 skipped=0 xml header
  local -a xmls=()
  shopt -s nullglob
  xmls=("$report_dir"/TEST-*.xml)
  shopt -u nullglob
  files=${#xmls[@]}
  if (( files == 0 )); then
    echo "${prefix}TEST_REPORT=FAIL (no JUnit XML files)" >&2
    return 1
  fi
  for xml in "${xmls[@]}"; do
    header="$(head -c 2048 "$xml")"
    if [[ $header =~ tests=\"([0-9]+)\" ]]; then
      (( total += BASH_REMATCH[1] )) || true
    else
      echo "${prefix}TEST_REPORT=FAIL (tests count missing: $xml)" >&2
      return 1
    fi
    if [[ $header =~ failures=\"([0-9]+)\" ]]; then
      (( failures += BASH_REMATCH[1] )) || true
    elif [[ -n $prefix ]]; then
      echo "${prefix}TEST_REPORT=FAIL (failures count missing)" >&2
      return 1
    fi
    if [[ $header =~ errors=\"([0-9]+)\" ]]; then
      (( errors += BASH_REMATCH[1] )) || true
    elif [[ -n $prefix ]]; then
      echo "${prefix}TEST_REPORT=FAIL (errors count missing)" >&2
      return 1
    fi
    if [[ -n $prefix ]]; then
      if [[ $header =~ skipped=\"([0-9]+)\" ]]; then
        (( skipped += BASH_REMATCH[1] )) || true
      else
        echo "${prefix}TEST_REPORT=FAIL (skipped count missing)" >&2
        return 1
      fi
    fi
  done
  echo "${prefix}JUNIT_XML_FILES=$files"
  echo "${prefix}JUNIT_TESTS=$total FAILURES=$failures ERRORS=$errors"
  if [[ -n $prefix ]]; then
    echo "${prefix}JUNIT_SKIPPED=$skipped"
  fi
  if (( total == 0 || failures > 0 || errors > 0 || skipped > 0 )); then
    echo "${prefix}TEST_REPORT=FAIL" >&2
    return 1
  fi
  echo "${prefix}TEST_REPORT=PASS"
}

coverage_summary() {
  local report=build/jacoco-report/jacoco.xml
  if [[ ! -s $report ]]; then
    echo 'JACOCO_XML=FAIL (missing report)' >&2
    return 1
  fi
  local kind counter missed covered total basis
  for kind in LINE BRANCH; do
    counter="$(grep -oE "<counter type=\"$kind\" missed=\"[0-9]+\" covered=\"[0-9]+\"/>" "$report" | tail -n 1 || true)"
    if [[ -z $counter ]]; then
      echo "JACOCO_${kind}=FAIL (root counter missing)" >&2
      return 1
    fi
    if [[ $counter =~ missed=\"([0-9]+)\" ]]; then
      missed=${BASH_REMATCH[1]}
    else
      return 1
    fi
    if [[ $counter =~ covered=\"([0-9]+)\" ]]; then
      covered=${BASH_REMATCH[1]}
    else
      return 1
    fi
    total=$((missed + covered))
    if ((total == 0)); then
      echo "JACOCO_${kind}=FAIL (zero denominator)" >&2
      return 1
    fi
    basis=$((10000 * covered / total))
    printf 'JACOCO_%s=%d.%02d%% (%d/%d)\n' "$kind" "$((basis / 100))" "$((basis % 100))" "$covered" "$total"
  done
  echo 'JACOCO_THRESHOLDS=PASS (Gradle verified LINE>=75%, BRANCH>=68%)'
}

case "$MODE" in
  detekt)
    # Keep the existing quality-detekt required context, now failing on either gate.
    echo '===== AQK-16 SPOTLESS KOTLIN + DETEKT + PMD CPD ====='
    bash ./gradlew spotlessKotlinCheck detekt aqk16CpdKotlin "${gradle_args[@]}"
    echo 'SPOTLESS_KOTLIN_CHECK=PASS'
    echo 'DETEKT_BASELINE=PASS'
    echo 'AQK16_CPD_DUPLICATION_GATE=PASS'
    echo '===== AQK-7 TEMPLATE IDENTITY STATIC CHECKS ====='
    identity_gradle spotlessKotlinCheck detekt
    echo 'AQK7_IDENTITY_STATIC_GATE=PASS'
    ;;
  tests)
    echo '===== AQK-5 TESTS ====='
    bash ./gradlew clean test "${gradle_args[@]}"
    test_summary
    echo '===== AQK-7 TEMPLATE IDENTITY TESTS AND CHECK ====='
    identity_gradle clean test validateIdentity checkIdentity
    test_summary tools/template-identity/build/test-results/test AQK7_IDENTITY_
    echo 'AQK7_IDENTITY_TEST_GATE=PASS'
    ;;
  coverage)
    # Woodpecker workflows do not share test artifacts: running the test
    # task here is intentional, so coverage is independently verifiable.
    echo '===== AQK-5 JACOCO COVERAGE ====='
    bash ./gradlew clean jacocoTestCoverageVerification "${gradle_args[@]}"
    test_summary
    coverage_summary
    ;;
  all)
    echo '===== AQK-16 FULL LOCAL CHECK ====='
    bash ./gradlew clean spotlessKotlinCheck check "${gradle_args[@]}"
    echo 'SPOTLESS_KOTLIN_CHECK=PASS'
    echo 'AQK16_CPD_DUPLICATION_GATE=PASS'
    test_summary
    coverage_summary
    echo '===== AQK-7 TEMPLATE IDENTITY FULL CHECK ====='
    identity_gradle clean spotlessKotlinCheck check
    test_summary tools/template-identity/build/test-results/test AQK7_IDENTITY_
    echo 'AQK7_IDENTITY_FULL_GATE=PASS'
    echo 'AQK_5_CI_QUALITY_GATE=PASS'
    ;;
esac
