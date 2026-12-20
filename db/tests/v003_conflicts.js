// Invoked only from the disposable V003 harness with a fresh database.
if (process.env.MONGODB_TEST_ALLOW_DROP !== "1" ||
    !/^api_quarkus_v003_ci_[0-9_]+conflicts$/.test(process.env.MONGODB_DATABASE)) {
    throw new Error("Disposable session fixture required");
}
const fixture = connect(process.env.MONGODB_URI).getSiblingDB(process.env.MONGODB_DATABASE);
const table = fixture.auth_sessions;
const registry = fixture.schema_migrations;
const specs = [
    ["currentTokenHash", "ux_auth_sessions_current_token_hash", {unique: true}],
    ["usedTokenHashes", "ix_auth_sessions_used_token_hashes", {}],
    ["absoluteExpiresAt", "ttl_auth_sessions_absolute_expires_at", {expireAfterSeconds: 0}]
];
const partial = {partialFilterExpression: {status: "ACTIVE"}};
const cases = [
    [0, "partial", partial], [1, "partial", partial], [2, "partial", partial],
    [0, "nonunique", {unique: false}], [1, "unique", {unique: true}], [2, "unique", {unique: true}],
    [0, "ttl", {expireAfterSeconds: 0}], [1, "ttl", {expireAfterSeconds: 1}],
    [2, "wrongTTL", {expireAfterSeconds: 60}], [2, "missingTTL", {}],
    ...specs.flatMap((_, n) => [
        [n, "sparse", {sparse: true}], [n, "hidden", {hidden: true}],
        [n, "collation", {collation: {locale: "en", strength: 2}}]
    ])
];
const migration = __dirname + "/../migrations/V003__auth_sessions.js";
const record = {_id: "V003__auth_sessions"};
let failures = 0;
for (const [n, kind, change] of cases) {
    const [field, name, defaults] = specs[n];
    const options = kind === "missingTTL" ? {} : {...defaults, ...change};
    table.createIndex({[field]: 1}, {name, ...options});
    const state = () => EJSON.stringify([table.find().toArray(), table.getIndexes()]);
    const before = state();
    let refused = false;
    try {
        load(migration);
    } catch (error) {
        if (!String(error).includes("Conflicting index definition")) throw error;
        refused = true;
    }
    const ok = refused && registry.countDocuments(record) === 0 && state() === before;
    print(field + "_" + kind + (ok ? "=PASS" : "=FAIL"));
    if (!ok) failures++;
    registry.deleteOne(record);
    table.dropIndexes();
}
if (failures) throw new Error("Conflicting indexes accepted or fixture mutated: " + failures);
