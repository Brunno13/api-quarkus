// V003 - Prepare auth sessions collection.
// Sessions track refresh token rotation for logout, expiry and reuse
// detection. Only SHA-256 hashes of refresh tokens are stored; raw token
// values are never persisted.
//
// Run as a controlled migration after V002.
// Never log token hashes or connection credentials.

const migrationId = "V003__auth_sessions";
const previousMigrationId = "V002__user_credentials";
const collectionName = "auth_sessions";

const uri = process.env.MONGODB_URI;
const databaseName = process.env.MONGODB_DATABASE;

if (!uri || !databaseName) {
    throw new Error(
        "MONGODB_URI and MONGODB_DATABASE are required"
    );
}

const database = connect(uri).getSiblingDB(databaseName);

const migrations = database.getCollection("schema_migrations");

// Enforce migration ordering.
if (!migrations.findOne({ _id: previousMigrationId })) {
    throw new Error(
        `Migration ${previousMigrationId} must be applied first`
    );
}

const collectionExists = database
    .getCollectionNames()
    .includes(collectionName);

const alreadyApplied = migrations.findOne({
    _id: migrationId
});

if (alreadyApplied && !collectionExists) {
    throw new Error(
        `Migration ${migrationId} recorded, but collection is missing`
    );
}

if (!collectionExists) {
    database.createCollection(collectionName);
}

const sessions = database.getCollection(collectionName);

// Domain UUIDs are stored as canonical lowercase strings.
const uuidPattern =
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

// Token material is stored only as lowercase SHA-256 hex digests.
const hashPattern = /^[0-9a-f]{64}$/;

// Validate existing documents without exposing token hashes.
const invalidSession = sessions.findOne({
    $or: [
        { _id: { $not: { $type: "string" } } },
        { _id: { $not: uuidPattern } },
        { userId: { $not: { $type: "string" } } },
        { userId: { $not: uuidPattern } },
        { status: { $nin: ["ACTIVE", "REVOKED"] } },
        {
            currentTokenHash: { $not: { $type: "string" } }
        },
        { currentTokenHash: { $not: hashPattern } },
        // Element-level shape of usedTokenHashes is enforced fail closed by
        // the repository mapper; the migration validates the container type.
        { usedTokenHashes: { $not: { $type: "array" } } },
        { createdAt: { $not: { $type: "date" } } },
        { lastUsedAt: { $not: { $type: "date" } } },
        {
            absoluteExpiresAt: { $not: { $type: "date" } }
        },
        { idleExpiresAt: { $not: { $type: "date" } } }
    ]
});

if (invalidSession) {
    throw new Error(
        "Auth sessions collection contains invalid documents"
    );
}

// Unique lookup index for the current token hash of each session.
const currentHashIndexName = "ux_auth_sessions_current_token_hash";
const usedHashesIndexName = "ix_auth_sessions_used_token_hashes";
const absoluteTtlIndexName = "ttl_auth_sessions_absolute_expires_at";

const indexes = sessions.getIndexes();

const findIndex = (name) =>
    indexes.find((index) => index.name === name);

const indexMatches = (index, key, extra) =>
    index &&
    Object.keys(index.key).length === 1 &&
    index.key[key] === 1 &&
    Object.entries(extra).every(
        ([field, expected]) => index[field] === expected
    );

const currentIndex = findIndex(currentHashIndexName);

if (
    currentIndex &&
    !indexMatches(currentIndex, "currentTokenHash", {
        unique: true
    })
) {
    throw new Error(
        `Conflicting index definition: ${currentHashIndexName}`
    );
}

if (!currentIndex) {
    sessions.createIndex(
        { currentTokenHash: 1 },
        { name: currentHashIndexName, unique: true }
    );
}

// Multikey lookup index over previously rotated hashes (reuse detection).
const usedIndexesIndex = findIndex(usedHashesIndexName);

if (
    usedIndexesIndex &&
    !indexMatches(usedIndexesIndex, "usedTokenHashes", {})
) {
    throw new Error(
        `Conflicting index definition: ${usedHashesIndexName}`
    );
}

if (!usedIndexesIndex) {
    sessions.createIndex(
        { usedTokenHashes: 1 },
        { name: usedHashesIndexName }
    );
}

// TTL cleanup of sessions past their absolute expiration.
const absoluteIndex = findIndex(absoluteTtlIndexName);

if (
    absoluteIndex &&
    !indexMatches(absoluteIndex, "absoluteExpiresAt", {
        expireAfterSeconds: 0
    })
) {
    throw new Error(
        `Conflicting index definition: ${absoluteTtlIndexName}`
    );
}

if (!absoluteIndex) {
    sessions.createIndex(
        { absoluteExpiresAt: 1 },
        {
            name: absoluteTtlIndexName,
            expireAfterSeconds: 0
        }
    );
}

// Verify every index after creation.
const verified = sessions.getIndexes();

const verify = (name, key, extra) => {
    const index = verified.find(
        (candidate) => candidate.name === name
    );
    if (!indexMatches(index, key, extra)) {
        throw new Error(`Index verification failed: ${name}`);
    }
};

verify(currentHashIndexName, "currentTokenHash", {
    unique: true
});
verify(usedHashesIndexName, "usedTokenHashes", {});
verify(absoluteTtlIndexName, "absoluteExpiresAt", {
    expireAfterSeconds: 0
});

migrations.updateOne(
    { _id: migrationId },
    { $setOnInsert: { appliedAt: new Date() } },
    { upsert: true }
);

print(`Migration ${migrationId}: OK`);