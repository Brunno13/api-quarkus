// V006 - Create centralized i18n dictionary collection and index (AQK-30).
// Run as a controlled migration after V005. Safe and idempotent.

const migrationId = "V006__i18n_messages";
const previousMigrationId = "V005__feature_modules";

const uri = process.env.MONGODB_URI;
const databaseName = process.env.MONGODB_DATABASE;

if (!uri || !databaseName) {
    throw new Error("MONGODB_URI and MONGODB_DATABASE are required");
}

const database = connect(uri).getSiblingDB(databaseName);
const migrations = database.getCollection("schema_migrations");

if (!migrations.findOne({ _id: previousMigrationId })) {
    throw new Error(`Migration ${previousMigrationId} must be applied first`);
}

const alreadyApplied = migrations.findOne({ _id: migrationId });
const collectionName = "i18n_messages";
const indexName = "ix_i18n_messages_system";
const expectedKey = { system: 1 };

function sameKey(actual, expected) {
    const aKeys = Object.keys(actual || {});
    const eKeys = Object.keys(expected);
    return aKeys.length === eKeys.length && eKeys.every((k, i) => aKeys[i] === k && actual[k] === expected[k]);
}

function matchesSpec(index) {
    return sameKey(index.key, expectedKey) &&
        (index.unique ?? false) === false &&
        (index.sparse ?? false) === false &&
        (index.hidden ?? false) === false &&
        (index.prepareUnique ?? false) === false &&
        index.partialFilterExpression === undefined &&
        index.expireAfterSeconds === undefined &&
        (!index.collation || index.collation.locale === "simple");
}

const existingCollections = database.getCollectionNames();
const exists = existingCollections.includes(collectionName);
if (alreadyApplied && !exists) {
    throw new Error(`Migration ${migrationId} recorded, but collection ${collectionName} is missing`);
}
if (!exists) {
    database.createCollection(collectionName);
}

const col = database.getCollection(collectionName);
const indexes = col.getIndexes();
const found = indexes.find(idx => idx.name === indexName);
if (found && !matchesSpec(found)) {
    throw new Error(`Conflicting index definition: ${indexName}`);
}
const sameKeyOther = indexes.find(idx => idx.name !== indexName && sameKey(idx.key, expectedKey));
if (sameKeyOther) {
    throw new Error(`Conflicting index definition: unexpected same-key index (${sameKeyOther.name})`);
}
if (!found) {
    col.createIndex(expectedKey, { name: indexName });
}

if (!alreadyApplied) {
    migrations.insertOne({ _id: migrationId, appliedAt: new Date() });
}
print(`Migration ${migrationId}: OK`);
