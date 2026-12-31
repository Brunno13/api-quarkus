// V007 - Add compound index for channel-scoped active session lookup and eviction (AQK-31).
// Run as a controlled migration after V006.
// Safe and idempotent for existing sessions without channel (treated as MOBILE).

const migrationId = "V007__auth_sessions_channel";
const previousMigrationId = "V006__i18n_messages";
const collectionName = "auth_sessions";
const indexName = "ix_auth_sessions_user_channel_status_last_used";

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

// Validate optional channel field when present (legacy sessions omit it and map to MOBILE).
// Guard null via $type inside $expr so arrays containing null (e.g. [null]) are also rejected.
const invalidChannel = sessions.findOne({
    channel: { $exists: true },
    $expr: {
        $and: [
            { $ne: [{ $type: "$channel" }, "null"] },
            {
                $cond: {
                    if: { $eq: [{ $type: "$channel" }, "string"] },
                    then: { $not: [{ $in: ["$channel", ["MOBILE", "WEB"]] }] },
                    else: true
                }
            }
        ]
    }
});

if (invalidChannel) {
    throw new Error(
        "Auth sessions collection contains invalid session channel"
    );
}

function hasExpectedKey(index) {
    const keys = Object.keys(index.key);
    return keys.length === 4 &&
        keys[0] === "userId" && index.key.userId === 1 &&
        keys[1] === "channel" && index.key.channel === 1 &&
        keys[2] === "status" && index.key.status === 1 &&
        keys[3] === "lastUsedAt" && index.key.lastUsedAt === -1;
}

function matchesChannelIndex(index) {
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
if (existing && !matchesChannelIndex(existing)) {
    throw new Error("Conflicting index definition: " + indexName);
}

const sameKeyDifferentName = indexes.find(index => index.name !== indexName && hasExpectedKey(index));
if (sameKeyDifferentName) {
    throw new Error("Conflicting index definition: unexpected index with same key");
}

if (!existing) {
    sessions.createIndex(
        { userId: 1, channel: 1, status: 1, lastUsedAt: -1 },
        { name: indexName }
    );
}

const verified = sessions.getIndexes().find(index => index.name === indexName);
if (!verified || !matchesChannelIndex(verified)) {
    throw new Error("Conflicting index definition: " + indexName);
}

migrations.updateOne(
    { _id: migrationId },
    { $setOnInsert: { appliedAt: new Date() } },
    { upsert: true }
);

print(`Migration ${migrationId}: OK`);
