// V008 - Add compound index on users for administrative status/role queries (AQK-32).
// Run as a controlled migration after V007.
// Safe and idempotent for legacy user documents omitting enabled, createdAt or lastLoginAt.

const migrationId = "V008__users_admin_indexes";
const previousMigrationId = "V007__auth_sessions_channel";
const collectionName = "users";
const indexName = "ix_users_enabled_roles";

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

const users = database.getCollection(collectionName);

function optionalTypeCheck(field, expectedType) {
    return {
        [field]: { $exists: true },
        $expr: {
            $and: [
                { $ne: [{ $type: `$${field}` }, "null"] },
                { $ne: [{ $type: `$${field}` }, expectedType] }
            ]
        }
    };
}

// Validate optional admin fields when present (legacy users omit them).
const invalidUser = users.findOne({
    $or: [
        optionalTypeCheck("enabled", "bool"),
        optionalTypeCheck("createdAt", "date"),
        optionalTypeCheck("lastLoginAt", "date")
    ]
});

if (invalidUser) {
    throw new Error(
        "Users collection contains invalid administrative metadata"
    );
}

function hasExpectedKey(index) {
    const keys = Object.keys(index.key);
    return keys.length === 2 &&
        keys[0] === "enabled" && index.key.enabled === 1 &&
        keys[1] === "roles" && index.key.roles === 1;
}

function matchesAdminIndex(index) {
    return hasExpectedKey(index) &&
        (index.unique ?? false) === false &&
        (index.sparse ?? false) === false &&
        (index.hidden ?? false) === false &&
        (index.prepareUnique ?? false) === false &&
        index.partialFilterExpression === undefined &&
        index.expireAfterSeconds === undefined &&
        (!index.collation || index.collation.locale === "simple");
}

const indexes = users.getIndexes();
const existing = indexes.find(index => index.name === indexName);
if (existing && !matchesAdminIndex(existing)) {
    throw new Error("Conflicting index definition: " + indexName);
}

const sameKeyDifferentName = indexes.find(index => index.name !== indexName && hasExpectedKey(index));
if (sameKeyDifferentName) {
    throw new Error("Conflicting index definition: unexpected index with same key");
}

if (!existing) {
    users.createIndex(
        { enabled: 1, roles: 1 },
        { name: indexName }
    );
}

const verified = users.getIndexes().find(index => index.name === indexName);
if (!verified || !matchesAdminIndex(verified)) {
    throw new Error("Conflicting index definition: " + indexName);
}

migrations.updateOne(
    { _id: migrationId },
    { $setOnInsert: { appliedAt: new Date() } },
    { upsert: true }
);

print(`Migration ${migrationId}: OK`);
