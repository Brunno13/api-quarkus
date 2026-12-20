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

// Preflight every definition before creating even the first missing index.
const contract = require(__dirname + "/auth_session_indexes.js");
const info = database.getCollectionInfos({name: collectionName})[0];
if (info.options.collation && info.options.collation.locale !== "simple") {
    throw new Error("Conflicting index definition: session collection collation");
}
const missing = contract.validate(sessions.getIndexes(), true);
for (const [field, name, options] of missing) {
    sessions.createIndex({[field]: 1}, {name, ...options});
}
contract.validate(sessions.getIndexes());

migrations.updateOne(
    { _id: migrationId },
    { $setOnInsert: { appliedAt: new Date() } },
    { upsert: true }
);

print(`Migration ${migrationId}: OK`);