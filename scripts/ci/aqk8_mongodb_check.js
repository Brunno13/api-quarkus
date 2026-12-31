// Run with mongosh --nodb. Refuse an unexpected server before loading any migration.
const run = process.env.CI_PIPELINE_NUMBER;
const name = process.env.MONGODB_DATABASE;
function requireCheck(condition, message) {
    if (!condition) throw new Error(message);
}

const e2e = process.env.AQK_HTTP_E2E === "1";
const prefix = e2e ? "api_quarkus_it_e2e_" : "api_quarkus_it_ci_";
requireCheck(/^[1-9][0-9]{0,17}$/.test(run) && name === prefix + run, "Invalid test database");
const database = connect(process.env.MONGODB_URI).getSiblingDB(name);
const admin = database.getSiblingDB("admin");
const options = admin.runCommand({ getCmdLineOpts: 1 });
requireCheck(options.ok === 1 && options.parsed.storage.dbPath === (e2e ? "/tmp/aqk-e2e-" : "/tmp/aqk-it-") + run,
    "Unexpected database server");

if (process.env.AQK_VERIFY_SCHEMA === "before") {
    const result = admin.runCommand({ listDatabases: 1, nameOnly: true });
    requireCheck(result.ok === 1 && result.databases.every(db => ["admin", "config", "local"].includes(db.name)),
        "Refusing to migrate a nonempty server");
} else {
    requireCheck(process.env.AQK_VERIFY_SCHEMA === "after", "Missing schema check mode");
    const migrations = database.getCollection("schema_migrations");
    for (const id of [
        "V001__users_email_unique",
        "V002__user_credentials",
        "V003__auth_sessions",
        "V004__auth_sessions_user_index",
        "V005__feature_modules",
        "V006__i18n_messages",
        "V007__auth_sessions_channel",
        "V008__users_admin_indexes",
    ]) {
        requireCheck(migrations.countDocuments({ _id: id }) === 1, "Missing migration record");
    }
    const email = database.users.getIndexes().find(index => index.name === "ux_users_email");
    requireCheck(email && email.unique && email.key.email === 1 && Object.keys(email.key).length === 1,
        "Missing unique email index");
    requireCheck(database.user_credentials.getIndexes().some(index => index.name === "_id_" && index.key._id === 1),
        "Missing credential ID index");
    // The OCI laboratory mounts this probe at /check.js and the migrations at /migrations.
    const directory = __dirname === "/" ? "/migrations" : __dirname + "/../../db/migrations";
    const contract = require(directory + "/auth_session_indexes.js");
    const info = database.getCollectionInfos({name: "auth_sessions"})[0];
    requireCheck(info && (!info.options.collation || info.options.collation.locale === "simple"),
        "Invalid session collection collation");
    const sessionIndexes = database.auth_sessions.getIndexes();
    contract.validate(sessionIndexes);
    const userStatus = sessionIndexes.find(index => index.name === "ix_auth_sessions_user_status_last_used");
    requireCheck(
        userStatus &&
            Object.keys(userStatus.key).length === 3 &&
            userStatus.key.userId === 1 &&
            userStatus.key.status === 1 &&
            userStatus.key.lastUsedAt === -1 &&
            (userStatus.unique ?? false) === false &&
            (userStatus.sparse ?? false) === false &&
            (userStatus.hidden ?? false) === false &&
            userStatus.partialFilterExpression === undefined &&
            userStatus.expireAfterSeconds === undefined,
        "Missing or invalid session user index",
    );
    const catalogSpecs = [
        ["V005", "feature_groups", "ix_feature_groups_enabled_order", { enabled: 1, order: 1 }, false],
        ["V005", "features", "ix_features_group_enabled_order", { groupId: 1, enabled: 1, order: 1 }, false],
        ["V005", "features", "ix_features_home_enabled_order", { showOnHome: 1, enabled: 1, homeOrder: 1, order: 1 }, false],
        ["V005", "user_feature_permissions", "ux_user_feature_permissions_user_feature", { userId: 1, featureId: 1 }, true],
        ["V005", "user_feature_permissions", "ix_user_feature_permissions_feature", { featureId: 1 }, false],
        ["V005", "feature_summaries", "ux_feature_summaries_user_feature", { userId: 1, featureId: 1 }, true],
        ["V005", "feature_summaries", "ix_feature_summaries_feature", { featureId: 1 }, false],
        ["V006", "i18n_messages", "ix_i18n_messages_system", { system: 1 }, false],
        ["V007", "auth_sessions", "ix_auth_sessions_user_channel_status_last_used", { userId: 1, channel: 1, status: 1, lastUsedAt: -1 }, false],
        ["V008", "users", "ix_users_enabled_roles", { enabled: 1, roles: 1 }, false],
    ];
    const collectionNames = database.getCollectionNames();
    for (const [version, colName, idxName, expectedKey, expectedUnique] of catalogSpecs) {
        requireCheck(collectionNames.includes(colName), "Missing " + version + " collection: " + colName);
        const found = database.getCollection(colName).getIndexes().find(index => index.name === idxName);
        const expectedKeys = Object.keys(expectedKey);
        requireCheck(
            found &&
                Object.keys(found.key).length === expectedKeys.length &&
                expectedKeys.every((k, i) => Object.keys(found.key)[i] === k && found.key[k] === expectedKey[k]) &&
                (found.unique ?? false) === expectedUnique &&
                (found.sparse ?? false) === false &&
                (found.hidden ?? false) === false &&
                found.partialFilterExpression === undefined &&
                found.expireAfterSeconds === undefined,
            "Missing or invalid " + version + " index: " + colName + "." + idxName,
        );
    }
}
