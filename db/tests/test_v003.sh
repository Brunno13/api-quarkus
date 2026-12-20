#!/usr/bin/env bash
set -euo pipefail

# DESTRUCTIVE TEST HARNESS.
# Run only against a dedicated, disposable MongoDB test instance.

if [[ "${MONGODB_TEST_ALLOW_DROP:-}" != "1" ]]; then
  echo "ERROR: MONGODB_TEST_ALLOW_DROP=1 is required." >&2
  exit 1
fi

: "${MONGODB_URI:?MONGODB_URI is required}"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
v001="${script_dir}/../migrations/V001__users_email_unique.js"
v002="${script_dir}/../migrations/V002__user_credentials.js"
v003="${script_dir}/../migrations/V003__auth_sessions.js"

for migration in "$v001" "$v002" "$v003"; do
  [[ -f "$migration" ]] || {
    echo "Missing migration: $migration" >&2
    exit 1
  }
done

# Fixture placeholder hash; never a real credential.
fixture_hash="$(printf 'a%.0s' {1..64})"

prefix="api_quarkus_v003_ci_$(date +%s)_$$_${RANDOM}"
databases=()

cleanup() {
  for database_name in "${databases[@]}"; do
    [[ "$database_name" == "${prefix}"* ]] || continue

    TEST_DB="$database_name" \
      mongosh "$MONGODB_URI" --quiet \
      --eval 'db.getSiblingDB(process.env.TEST_DB).dropDatabase()' \
      >/dev/null 2>&1 || true
  done
}

trap cleanup EXIT

run_migration() {
  local migration="$1"
  local database_name="$2"

  MONGODB_URI="$MONGODB_URI" \
  MONGODB_DATABASE="$database_name" \
    mongosh --nodb --quiet --file "$migration"
}

mongo_eval() {
  local database_name="$1"
  local expression="$2"

  TEST_DB="$database_name" \
    mongosh "$MONGODB_URI" --quiet --eval "$expression"
}

expect_v003_failure() {
  local database_name="$1"
  local test_name="$2"
  local expected_message="$3"
  local output

  if output="$(run_migration "$v003" "$database_name" 2>&1)"; then
    echo "FAIL: $test_name unexpectedly succeeded" >&2
    exit 1
  fi

  if [[ "$output" != *"$expected_message"* ]]; then
    echo "$output" >&2
    echo "FAIL: unexpected error for $test_name" >&2
    exit 1
  fi

  echo "${test_name}=PASS"
}

# Valid session document with ISO dates; the harness converts them to BSON
# dates at insert time. Token material is a fixture placeholder.
insert_fixture_session() {
  local database_name="$1"

  TEST_DB="$database_name" TEST_HASH="$fixture_hash" \
    mongosh "$MONGODB_URI" --quiet --eval '
      const d = db.getSiblingDB(process.env.TEST_DB);

      const now = Date.now();
      d.auth_sessions.insertOne({
        _id: "660e8400-e29b-41d4-a716-446655440000",
        userId: "550e8400-e29b-41d4-a716-446655440000",
        status: "ACTIVE",
        currentTokenHash: process.env.TEST_HASH,
        usedTokenHashes: [],
        createdAt: new Date(now),
        lastUsedAt: new Date(now),
        absoluteExpiresAt: new Date(now + 2592000000),
        idleExpiresAt: new Date(now + 604800000),
        revokedAt: null
      });

      if (d.auth_sessions.countDocuments({}) !== 1) {
        throw new Error("Fixture session was not created");
      }

      print("FIXTURE_INSERTED=PASS");
  ' >/dev/null
}

echo "===== FRESH SESSION COLLECTION ====="

fresh_db="${prefix}_fresh"
databases+=("$fresh_db")

run_migration "$v001" "$fresh_db"
run_migration "$v002" "$fresh_db"

mongo_eval "$fresh_db" '
  const d = db.getSiblingDB(process.env.TEST_DB);

  if (d.getCollectionNames().includes("auth_sessions")) {
    throw new Error("Sessions collection already exists");
  }
'

run_migration "$v003" "$fresh_db"

mongo_eval "$fresh_db" '
  const d = db.getSiblingDB(process.env.TEST_DB);

  if (!d.getCollectionNames().includes("auth_sessions")) {
    throw new Error("Sessions collection was not created");
  }

  const indexes = d.auth_sessions.getIndexes();

  const current = indexes.find(
    index => index.name === "ux_auth_sessions_current_token_hash"
  );

  if (
    !current ||
    current.key.currentTokenHash !== 1 ||
    current.unique !== true
  ) {
    throw new Error("Invalid current token hash index");
  }

  const used = indexes.find(
    index => index.name === "ix_auth_sessions_used_token_hashes"
  );

  if (!used || used.key.usedTokenHashes !== 1) {
    throw new Error("Invalid used token hashes index");
  }

  const ttl = indexes.find(
    index => index.name === "ttl_auth_sessions_absolute_expires_at"
  );

  if (
    !ttl ||
    ttl.key.absoluteExpiresAt !== 1 ||
    ttl.expireAfterSeconds !== 0
  ) {
    throw new Error("Invalid absolute expiration TTL index");
  }

  if (d.auth_sessions.countDocuments({}) !== 0) {
    throw new Error("New sessions collection is not empty");
  }

  if (
    d.schema_migrations.countDocuments({
      _id: "V003__auth_sessions"
    }) !== 1
  ) {
    throw new Error("V003 migration was not registered");
  }

  print("FRESH_COLLECTION=PASS");
'

echo "===== MISSING V002 ====="

missing_v002_db="${prefix}_missing_v002"
databases+=("$missing_v002_db")

run_migration "$v001" "$missing_v002_db"

expect_v003_failure \
  "$missing_v002_db" \
  "MISSING_V002" \
  "must be applied first"

echo "===== FIRST EXECUTION WITH EXISTING DATA ====="

main_db="${prefix}_main"
databases+=("$main_db")

run_migration "$v001" "$main_db"
run_migration "$v002" "$main_db"

# A valid session document exists before V003 runs; the migration must
# accept it, create the indexes and register itself.
insert_fixture_session "$main_db"

run_migration "$v003" "$main_db"

original_date="$(mongo_eval "$main_db" '
  const d = db.getSiblingDB(process.env.TEST_DB);
  const record = d.schema_migrations.findOne({
    _id: "V003__auth_sessions"
  });

  if (!record) {
    throw new Error("V003 migration record missing");
  }

  print(record.appliedAt.toISOString());
')"

echo "===== IDEMPOTENCY AND UNIQUENESS ====="

run_migration "$v003" "$main_db"

FIXTURE_HASH="$fixture_hash" ORIGINAL_DATE="$original_date" TEST_DB="$main_db" \
  mongosh "$MONGODB_URI" --quiet --eval '
    const d = db.getSiblingDB(process.env.TEST_DB);

    const records = d.schema_migrations.find({
      _id: "V003__auth_sessions"
    }).toArray();

    if (
      records.length !== 1 ||
      records[0].appliedAt.toISOString() !==
        process.env.ORIGINAL_DATE
    ) {
      throw new Error("Migration idempotency failed");
    }

    if (d.auth_sessions.countDocuments({}) !== 1) {
      throw new Error("Existing sessions were modified");
    }

    const indexes = d.auth_sessions.getIndexes();

    if (
      !indexes.find(i => i.name === "ux_auth_sessions_current_token_hash") ||
      !indexes.find(i => i.name === "ix_auth_sessions_used_token_hashes") ||
      !indexes.find(i => i.name === "ttl_auth_sessions_absolute_expires_at")
    ) {
      throw new Error("Session indexes were removed");
    }

    print("IDEMPOTENCY=PASS");
    print("EXISTING_SESSION_PRESERVED=PASS");

    let duplicateRejected = false;

    try {
      d.auth_sessions.insertOne({
        _id: "660e8400-e29b-41d4-a716-446655440001",
        userId: "550e8400-e29b-41d4-a716-446655440001",
        status: "ACTIVE",
        currentTokenHash: process.env.FIXTURE_HASH,
        usedTokenHashes: [],
        createdAt: new Date(),
        lastUsedAt: new Date(),
        absoluteExpiresAt: new Date(Date.now() + 60000),
        idleExpiresAt: new Date(Date.now() + 30000),
        revokedAt: null
      });
    } catch (error) {
      if (error.code !== 11000) throw error;
      duplicateRejected = true;
    }

    if (
      !duplicateRejected ||
      d.auth_sessions.countDocuments({
        currentTokenHash: process.env.FIXTURE_HASH
      }) !== 1
    ) {
      throw new Error("Duplicate current token hash was not rejected");
    }

    print("DUPLICATE_CURRENT_HASH=PASS");
'

echo "===== RECORDED MIGRATION WITHOUT COLLECTION ====="

missing_collection_db="${prefix}_missing_collection"
databases+=("$missing_collection_db")

run_migration "$v001" "$missing_collection_db"
run_migration "$v002" "$missing_collection_db"

mongo_eval "$missing_collection_db" '
  const d = db.getSiblingDB(process.env.TEST_DB);

  d.schema_migrations.insertOne({
    _id: "V003__auth_sessions",
    appliedAt: new Date()
  });
'

expect_v003_failure \
  "$missing_collection_db" \
  "MISSING_COLLECTION" \
  "recorded, but collection is missing"

mongo_eval "$missing_collection_db" '
  const d = db.getSiblingDB(process.env.TEST_DB);

  if (
    d.getCollectionNames().includes("auth_sessions") ||
    d.schema_migrations.countDocuments({
      _id: "V003__auth_sessions"
    }) !== 1
  ) {
    throw new Error("Failed migration changed database state");
  }

  print("MISSING_COLLECTION_STATE=PASS");
'

test_invalid_session() {
  local name="$1"
  local document_json="$2"
  local database_name="${prefix}_${name}"

  databases+=("$database_name")

  run_migration "$v001" "$database_name" >/dev/null
  run_migration "$v002" "$database_name" >/dev/null

  # The invalid document is inserted before V003 runs; the implicit
  # collection creation must not let the migration register itself.
  TEST_CASE="$name" TEST_DB="$database_name" TEST_DOCUMENT="$document_json" \
    mongosh "$MONGODB_URI" --quiet --eval '
      const d = db.getSiblingDB(process.env.TEST_DB);
      const document = JSON.parse(process.env.TEST_DOCUMENT);

      // Keep every unrelated field valid so each negative case tests one rule.
      if (process.env.TEST_CASE !== "STRING_DATES") {
        for (const field of ["createdAt", "lastUsedAt", "absoluteExpiresAt", "idleExpiresAt"]) {
          if (field in document) document[field] = new Date(document[field]);
        }
      }
      d.auth_sessions.insertOne(document);

      if (d.auth_sessions.countDocuments({}) !== 1) {
        throw new Error("Invalid fixture was not created");
      }
    ' >/dev/null

  expect_v003_failure \
    "$database_name" \
    "$name" \
    "contains invalid documents"

  mongo_eval "$database_name" '
    const d = db.getSiblingDB(process.env.TEST_DB);

    if (
      d.auth_sessions.countDocuments({}) !== 1 ||
      d.schema_migrations.countDocuments({
        _id: "V003__auth_sessions"
      }) !== 0
    ) {
      throw new Error("Failed migration changed database state");
    }
  '
}

echo "===== INVALID SESSION DOCUMENTS ====="

test_invalid_session \
  "INVALID_UUID" \
  '{"_id":"not-a-uuid","userId":"550e8400-e29b-41d4-a716-446655440009","status":"ACTIVE","currentTokenHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

test_invalid_session \
  "MISSING_USER_ID" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440002","status":"ACTIVE","currentTokenHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

test_invalid_session \
  "UNKNOWN_STATUS" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440003","userId":"550e8400-e29b-41d4-a716-446655440009","status":"SUSPENDED","currentTokenHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

test_invalid_session \
  "UPPERCASE_HASH" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440004","userId":"550e8400-e29b-41d4-a716-446655440009","status":"ACTIVE","currentTokenHash":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

test_invalid_session \
  "SHORT_HASH" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440005","userId":"550e8400-e29b-41d4-a716-446655440009","status":"ACTIVE","currentTokenHash":"aaabbb","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

test_invalid_session \
  "MISSING_DATES" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440006","userId":"550e8400-e29b-41d4-a716-446655440009","status":"ACTIVE","currentTokenHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","usedTokenHashes":[]}'

test_invalid_session \
  "STRING_DATES" \
  '{"_id":"660e8400-e29b-41d4-a716-446655440007","userId":"550e8400-e29b-41d4-a716-446655440009","status":"ACTIVE","currentTokenHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","usedTokenHashes":[],"createdAt":"2026-12-19T21:00:00Z","lastUsedAt":"2026-12-19T21:00:00Z","absoluteExpiresAt":"2027-01-18T21:00:00Z","idleExpiresAt":"2026-12-26T21:00:00Z","revokedAt":null}'

conflict_db="${prefix}_conflicts"
databases+=("$conflict_db")
run_migration "$v001" "$conflict_db"
run_migration "$v002" "$conflict_db"
insert_fixture_session "$conflict_db"
MONGODB_DATABASE="$conflict_db" mongosh --norc --nodb --quiet --file "$script_dir/v003_conflicts.js"

echo "V003_AUTOMATED_TEST=PASS"
