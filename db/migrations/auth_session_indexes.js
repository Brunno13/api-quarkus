// Shared by V003 and the CI schema probe. Standard getIndexes metadata
// (v, ns, background, storageEngine) does not change the index contract.
const definitions = [
    ["currentTokenHash", "ux_auth_sessions_current_token_hash", {unique: true}],
    ["usedTokenHashes", "ix_auth_sessions_used_token_hashes", {}],
    ["absoluteExpiresAt", "ttl_auth_sessions_absolute_expires_at", {expireAfterSeconds: 0}]
];

function matches(index, field, options) {
    return Object.keys(index.key).length === 1 && index.key[field] === 1 &&
        (index.unique ?? false) === (options.unique ?? false) &&
        (index.sparse ?? false) === false && (index.hidden ?? false) === false &&
        (index.prepareUnique ?? false) === false &&
        index.partialFilterExpression === undefined &&
        index.expireAfterSeconds === options.expireAfterSeconds &&
        (!index.collation || index.collation.locale === "simple");
}

function validate(indexes, allowMissing = false) {
    const missing = [];
    for (const [field, name, options] of definitions) {
        const found = indexes.find(index => index.name === name);
        if (!found && allowMissing) {
            missing.push([field, name, options]);
        } else if (!found || !matches(found, field, options)) {
            throw new Error("Conflicting index definition: " + name);
        }
    }
    // A second unique or TTL index can still reject writes or delete sessions
    // prematurely even if all three named indexes are correct.
    for (const index of indexes) {
        if (index.name === "_id_" || definitions.some(([, name]) => name === index.name)) continue;
        if (index.unique || index.prepareUnique || index.expireAfterSeconds !== undefined ||
            definitions.some(([field]) => Object.keys(index.key).length === 1 && field in index.key)) {
            throw new Error("Conflicting index definition: unexpected session constraint");
        }
    }
    return missing;
}

module.exports = {validate};
