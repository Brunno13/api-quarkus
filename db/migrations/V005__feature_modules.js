// V005 - Create collections and indexes for feature catalog, menu groups,
// real-time user feature permissions and fallback Home summaries (AQK-28).
// Run as a controlled migration after V004. Safe and idempotent.

const migrationId = "V005__feature_modules";
const previousMigrationId = "V004__auth_sessions_user_index";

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

const specs = [
    {
        collection: "feature_groups",
        indexes: [
            { name: "ix_feature_groups_enabled_order", key: { enabled: 1, order: 1 }, unique: false },
        ],
    },
    {
        collection: "features",
        indexes: [
            { name: "ix_features_group_enabled_order", key: { groupId: 1, enabled: 1, order: 1 }, unique: false },
            { name: "ix_features_home_enabled_order", key: { showOnHome: 1, enabled: 1, homeOrder: 1, order: 1 }, unique: false },
        ],
    },
    {
        collection: "user_feature_permissions",
        indexes: [
            { name: "ux_user_feature_permissions_user_feature", key: { userId: 1, featureId: 1 }, unique: true },
            { name: "ix_user_feature_permissions_feature", key: { featureId: 1 }, unique: false },
        ],
    },
    {
        collection: "feature_summaries",
        indexes: [
            { name: "ux_feature_summaries_user_feature", key: { userId: 1, featureId: 1 }, unique: true },
            { name: "ix_feature_summaries_feature", key: { featureId: 1 }, unique: false },
        ],
    },
];

function sameKey(actual, expected) {
    const aKeys = Object.keys(actual || {});
    const eKeys = Object.keys(expected);
    return aKeys.length === eKeys.length && eKeys.every((k, i) => aKeys[i] === k && actual[k] === expected[k]);
}

function matchesSpec(index, spec) {
    return sameKey(index.key, spec.key) &&
        (index.unique ?? false) === spec.unique &&
        (index.sparse ?? false) === false &&
        (index.hidden ?? false) === false &&
        (index.prepareUnique ?? false) === false &&
        index.partialFilterExpression === undefined &&
        index.expireAfterSeconds === undefined &&
        (!index.collation || index.collation.locale === "simple");
}

const existingCollections = database.getCollectionNames();
for (const entry of specs) {
    const exists = existingCollections.includes(entry.collection);
    if (alreadyApplied && !exists) {
        throw new Error(`Migration ${migrationId} recorded, but collection ${entry.collection} is missing`);
    }
    if (!exists) {
        database.createCollection(entry.collection);
    }
    const col = database.getCollection(entry.collection);
    const indexes = col.getIndexes();
    for (const spec of entry.indexes) {
        const found = indexes.find(idx => idx.name === spec.name);
        if (found && !matchesSpec(found, spec)) {
            throw new Error(`Conflicting index definition: ${spec.name}`);
        }
        const sameKeyOther = indexes.find(idx => idx.name !== spec.name && sameKey(idx.key, spec.key));
        if (sameKeyOther) {
            throw new Error(`Conflicting index definition: unexpected same-key index (${sameKeyOther.name})`);
        }
        if (!found) {
            const opts = { name: spec.name };
            if (spec.unique) opts.unique = true;
            col.createIndex(spec.key, opts);
        }
    }
}

if (!alreadyApplied) {
    migrations.insertOne({ _id: migrationId, appliedAt: new Date() });
}
print(`Migration ${migrationId}: OK`);
