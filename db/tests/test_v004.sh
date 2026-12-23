#!/usr/bin/env bash
# Disposable MongoDB test harness for V004__auth_sessions_user_index.
# Requires mongosh and a local disposable MongoDB instance reachable via MONGODB_URI.
set -euo pipefail

cd "$(dirname "$0")/../.."

: "${MONGODB_URI:?MONGODB_URI is required}"
: "${MONGODB_TEST_ALLOW_DROP:?Set MONGODB_TEST_ALLOW_DROP=1 to allow disposable DB cleanup}"
[[ "$MONGODB_TEST_ALLOW_DROP" == "1" ]] || { echo "Refusing without MONGODB_TEST_ALLOW_DROP=1" >&2; exit 1; }

db="api_quarkus_v004_ci_$$"
export MONGODB_DATABASE="$db"
export MONGOSH_DISABLE_TELEMETRY=1

cleanup() {
  mongosh --norc --nodb --quiet --eval "connect(process.env.MONGODB_URI).getSiblingDB(process.env.MONGODB_DATABASE).dropDatabase();" >/dev/null 2>&1 || true
}
trap cleanup EXIT

run_file() {
  mongosh --norc --nodb --quiet --file "$1"
}

run_eval() {
  mongosh --norc --nodb --quiet --eval "$1"
}

# 1. Refuse V004 before V003.
if run_file db/migrations/V004__auth_sessions_user_index.js >/dev/null 2>&1; then
  echo "FAIL: V004 should fail before V003" >&2
  exit 1
fi
echo "V004_REQUIRES_V003=PASS"

# 2. Apply V001-V003, seed legacy session without metadata, apply V004 twice.
run_file db/migrations/V001__users_email_unique.js
run_file db/migrations/V002__user_credentials.js
run_file db/migrations/V003__auth_sessions.js
run_eval '
const db = connect(process.env.MONGODB_URI).getSiblingDB(process.env.MONGODB_DATABASE);
db.auth_sessions.insertOne({
  _id: "11111111-1111-4111-8111-111111111111",
  userId: "22222222-2222-4222-8222-222222222222",
  status: "ACTIVE",
  currentTokenHash: "a".repeat(64),
  usedTokenHashes: [],
  createdAt: new Date(),
  lastUsedAt: new Date(),
  absoluteExpiresAt: new Date(Date.now() + 3600000),
  idleExpiresAt: new Date(Date.now() + 1800000)
});
'
run_file db/migrations/V004__auth_sessions_user_index.js
run_file db/migrations/V004__auth_sessions_user_index.js
echo "V004_LEGACY_AND_IDEMPOTENT=PASS"

# 3. Reject non-string metadata with controlled error (not $strLenCP server error).
run_eval '
const db = connect(process.env.MONGODB_URI).getSiblingDB(process.env.MONGODB_DATABASE);
db.auth_sessions.updateOne(
  { _id: "11111111-1111-4111-8111-111111111111" },
  { $set: { userAgent: 12345 } }
);
'
if out=$(run_file db/migrations/V004__auth_sessions_user_index.js 2>&1); then
  echo "FAIL: V004 should reject non-string userAgent" >&2
  exit 1
fi
[[ "$out" == *"invalid session metadata"* ]] || { echo "FAIL: unexpected error: $out" >&2; exit 1; }
echo "V004_NON_STRING_METADATA_REJECTED=PASS"

# 4. Reject same-key conflicting index with different name.
run_eval '
const db = connect(process.env.MONGODB_URI).getSiblingDB(process.env.MONGODB_DATABASE);
db.auth_sessions.updateOne(
  { _id: "11111111-1111-4111-8111-111111111111" },
  { $unset: { userAgent: "" } }
);
db.auth_sessions.dropIndex("ix_auth_sessions_user_status_last_used");
db.auth_sessions.createIndex({ userId: 1, status: 1, lastUsedAt: -1 }, { name: "unexpected_name" });
'
if out=$(run_file db/migrations/V004__auth_sessions_user_index.js 2>&1); then
  echo "FAIL: V004 should reject conflicting same-key index" >&2
  exit 1
fi
[[ "$out" == *"Conflicting index definition"* ]] || { echo "FAIL: unexpected error: $out" >&2; exit 1; }
echo "V004_CONFLICTING_INDEX_REJECTED=PASS"
