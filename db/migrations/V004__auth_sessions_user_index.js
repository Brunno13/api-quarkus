// V004 - Add compound index for listing and revoking active sessions by user.
// Run as a controlled migration after V003.
// Safe and idempotent for existing sessions without userAgent or ipAddress.

const migrationId = "V004__auth_sessions_user_index";
const previousMigrationId = "V003__auth_sessions";
const collectionName = "auth_sessions";
const indexName = "ix_auth_sessions_user_status_last_used";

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
    throw new Error(
        `Collection ${collectionName} is missing`
    );
}

const sessions = database.getCollection(collectionName);

// Validate optional metadata fields when present without exposing values.
// Guard $strLenCP with $cond so non-string values return a controlled error
// instead of throwing a server-side type error.
const invalidMetadata = sessions.findOne({
    $or: [
        {
            userAgent: { $exists: true, $ne: null },
            $expr: {
                $cond: {
                    if: { $eq: [{ $type: "$userAgent" }, "string"] },
                    then: { $gt: [{ $strLenCP: "$userAgent" }, 256] },
                    else: true
                }
            }
        },
        {
            ipAddress: { $exists: true, $ne: null },
            $expr: {
                $cond: {
                    if: { $eq: [{ $type: "$ipAddress" }, "string"] },
                    then: { $gt: [{ $strLenCP: "$ipAddress" }, 64] },
                    else: true
                }
            }
        }
    ]
});

if (invalidMetadata) {
    throw new Error(
        "Auth sessions collection contains invalid session metadata"
    );
}

function hasExpectedKey(index) {
    const keys = Object.keys(index.key);
    return keys.length === 3 &&
        index.key.userId === 1 &&
        index.key.status === 1 &&
        index.key.lastUsedAt === -1;
}

function matchesUserStatusIndex(index) {
    return hasExpectedKey(index) &&
        (index.unique ?? false) === false &&
        (index.sparse ?? false) === false &&
        (index.hidden ?? false) === false &&
        (index.prepareUnique ?? false) === false &&
        index.partialFilterExpression === undefined &&
        index.expireAfterSeconds === undefined &&
        (!index.collation || index.collation.locale === "simple");
}

const indexes = sessions.getIndexes();
const existing = indexes.find(index => index.name === indexName);
if (existing && !matchesUserStatusIndex(existing)) {
    throw new Error("Conflicting index definition: " + indexName);
}

const sameKeyDifferentName = indexes.find(index => index.name !== indexName && hasExpectedKey(index));
if (sameKeyDifferentName) {
    throw new Error("Conflicting index definition: unexpected index with same key");
}

if (!existing) {
    sessions.createIndex(
        { userId: 1, status: 1, lastUsedAt: -1 },
        { name: indexName }
    );
}

const verified = sessions.getIndexes().find(index => index.name === indexName);
if (!verified || !matchesUserStatusIndex(verified)) {
    throw new Error("Conflicting index definition: " + indexName);
}

migrations.updateOne(
    { _id: migrationId },
    { $setOnInsert: { appliedAt: new Date() } },
    { upsert: true }
);

print(`Migration ${migrationId}: OK`);
