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
    for (const id of ["V001__users_email_unique", "V002__user_credentials", "V003__auth_sessions"]) {
        requireCheck(migrations.countDocuments({ _id: id }) === 1, "Missing migration record");
    }
    const email = database.users.getIndexes().find(index => index.name === "ux_users_email");
    requireCheck(email && email.unique && email.key.email === 1 && Object.keys(email.key).length === 1,
        "Missing unique email index");
    requireCheck(database.user_credentials.getIndexes().some(index => index.name === "_id_" && index.key._id === 1),
        "Missing credential ID index");
    const sessions = database.getCollection("auth_sessions");
    const currentHash = sessions.getIndexes().find(index => index.name === "ux_auth_sessions_current_token_hash");
    requireCheck(currentHash && currentHash.unique && currentHash.key.currentTokenHash === 1
        && Object.keys(currentHash.key).length === 1, "Missing unique current token hash index");
    const usedHashes = sessions.getIndexes().find(index => index.name === "ix_auth_sessions_used_token_hashes");
    requireCheck(usedHashes && usedHashes.key.usedTokenHashes === 1
        && Object.keys(usedHashes.key).length === 1, "Missing used token hashes index");
    const absoluteTtl = sessions.getIndexes().find(index => index.name === "ttl_auth_sessions_absolute_expires_at");
    requireCheck(absoluteTtl && absoluteTtl.key.absoluteExpiresAt === 1
        && absoluteTtl.expireAfterSeconds === 0, "Missing absolute expiration TTL index");
}
