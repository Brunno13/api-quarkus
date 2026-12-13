// Run with mongosh --nodb. Refuse an unexpected server before loading any migration.
const run = process.env.CI_PIPELINE_NUMBER;
const name = process.env.MONGODB_DATABASE;
function requireCheck(condition, message) {
    if (!condition) throw new Error(message);
}

requireCheck(/^[1-9][0-9]{0,17}$/.test(run) && name === "api_quarkus_it_ci_" + run, "Invalid test database");
const database = connect(process.env.MONGODB_URI).getSiblingDB(name);
const admin = database.getSiblingDB("admin");
const options = admin.runCommand({ getCmdLineOpts: 1 });
requireCheck(options.ok === 1 && options.parsed.storage.dbPath === "/tmp/aqk-it-" + run,
    "Unexpected database server");

if (process.env.AQK_VERIFY_SCHEMA === "before") {
    const result = admin.runCommand({ listDatabases: 1, nameOnly: true });
    requireCheck(result.ok === 1 && result.databases.every(db => ["admin", "config", "local"].includes(db.name)),
        "Refusing to migrate a nonempty server");
} else {
    requireCheck(process.env.AQK_VERIFY_SCHEMA === "after", "Missing schema check mode");
    const migrations = database.getCollection("schema_migrations");
    for (const id of ["V001__users_email_unique", "V002__user_credentials"]) {
        requireCheck(migrations.countDocuments({ _id: id }) === 1, "Missing migration record");
    }
    const email = database.users.getIndexes().find(index => index.name === "ux_users_email");
    requireCheck(email && email.unique && email.key.email === 1 && Object.keys(email.key).length === 1,
        "Missing unique email index");
    requireCheck(database.user_credentials.getIndexes().some(index => index.name === "_id_" && index.key._id === 1),
        "Missing credential ID index");
}
