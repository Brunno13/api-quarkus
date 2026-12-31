package br.com.brunno.shared.persistence

import com.mongodb.WriteConcern
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Collation
import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Projections
import com.mongodb.client.model.UpdateOptions
import org.bson.Document
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Built-in versioned MongoDB migrations (`V001`–`V008`) compatible with
 * `schema_migrations` and the offline `db/migrations/V00*.js` scripts.
 *
 * Every migration is idempotent: on an already-migrated database it verifies
 * collection and index invariants without modifying data and returns
 * [MigrationOutcome.ALREADY_APPLIED].
 */
object MongoSchemaMigrations {
    const val SCHEMA_MIGRATIONS_COLLECTION = "schema_migrations"

    private const val V001_ID = "V001__users_email_unique"
    private const val V002_ID = "V002__user_credentials"
    private const val V003_ID = "V003__auth_sessions"
    private const val V004_ID = "V004__auth_sessions_user_index"
    private const val V005_ID = "V005__feature_modules"
    private const val V006_ID = "V006__i18n_messages"
    private const val V007_ID = "V007__auth_sessions_channel"
    private const val V008_ID = "V008__users_admin_indexes"

    private const val USERS_COLLECTION = "users"
    private const val USERS_EMAIL_INDEX = "ux_users_email"
    private const val USERS_ADMIN_INDEX = "ix_users_enabled_roles"
    private const val CREDENTIALS_COLLECTION = "user_credentials"
    private const val SESSIONS_COLLECTION = "auth_sessions"
    private const val SESSIONS_CURRENT_INDEX = "ux_auth_sessions_current_token_hash"
    private const val SESSIONS_USED_INDEX = "ix_auth_sessions_used_token_hashes"
    private const val SESSIONS_TTL_INDEX = "ttl_auth_sessions_absolute_expires_at"
    private const val SESSIONS_USER_INDEX = "ix_auth_sessions_user_status_last_used"
    private const val SESSIONS_CHANNEL_INDEX = "ix_auth_sessions_user_channel_status_last_used"

    private const val USER_STATUS_KEY_FIELDS = 3
    private const val MAX_USER_AGENT_CODE_POINTS = 256
    private const val MAX_IP_ADDRESS_CODE_POINTS = 64

    private val HASH_REGEX = Regex("^[0-9a-f]{64}$")
    private val BLANK_REGEX = Regex("^\\s*$")

    fun all(): List<MongoSchemaMigration> =
        listOf(
            V001UsersEmailUnique(),
            V002UserCredentials(),
            V003AuthSessions(),
            V004AuthSessionsUserIndex(),
            V005FeatureModules(),
            V006I18nMessages(),
            V007AuthSessionsChannel(),
            V008UsersAdminIndexes(),
        )

    private class V001UsersEmailUnique : MongoSchemaMigration {
        override val id: String = V001_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            val alreadyApplied = ensureOrRequireCollection(database, id, USERS_COLLECTION)
            val users = database.getCollection(USERS_COLLECTION)
            val existing = checkExistingIndexes(users, alreadyApplied)

            if (existing == null) {
                validateUsersEmails(users)
                users.createIndex(
                    Document("email", 1),
                    IndexOptions()
                        .name(USERS_EMAIL_INDEX)
                        .unique(true)
                        .collation(Collation.builder().locale("simple").build()),
                )
            }

            val verified = users.listIndexes().toList().find { it.getString("name") == USERS_EMAIL_INDEX }
            if (verified == null || !matchesEmailIndex(verified)) {
                fail(id, "index verification failed: $USERS_EMAIL_INDEX")
            }
            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied) MigrationOutcome.ALREADY_APPLIED else MigrationOutcome.APPLIED
        }

        private fun checkExistingIndexes(
            users: MongoCollection<Document>,
            alreadyApplied: Boolean,
        ): Document? {
            val indexes = users.listIndexes().toList()
            val existing = indexes.find { it.getString("name") == USERS_EMAIL_INDEX }
            if (existing != null && !matchesEmailIndex(existing)) {
                fail(id, "conflicting index definition: $USERS_EMAIL_INDEX")
            }
            val conflicting =
                indexes.find { index ->
                    val key = index["key"] as? Document
                    key != null &&
                        key.size == 1 &&
                        key.intValue("email") == 1 &&
                        index.getString("name") != USERS_EMAIL_INDEX
                }
            if (conflicting != null) {
                fail(id, "conflicting email index: ${conflicting.getString("name")}")
            }
            if (alreadyApplied && existing == null) {
                fail(id, "migration recorded but $USERS_EMAIL_INDEX is missing")
            }
            return existing
        }

        private fun matchesEmailIndex(index: Document): Boolean {
            val key = index["key"] as? Document ?: return false
            return index.getString("name") == USERS_EMAIL_INDEX &&
                key.size == 1 &&
                key.intValue("email") == 1 &&
                hasStandardIndexOptions(index, unique = true)
        }

        private fun validateUsersEmails(users: MongoCollection<Document>) {
            val invalid =
                users
                    .find(
                        Document(
                            "\$or",
                            listOf(notType("email", "string"), Document("email", "")),
                        ),
                    ).projection(Projections.include("_id"))
                    .first()
            if (invalid != null) {
                fail(id, "users collection contains invalid emails")
            }
            val notNormalized =
                users
                    .aggregate(
                        listOf(
                            Document(
                                "\$match",
                                Document(
                                    "\$expr",
                                    Document(
                                        "\$ne",
                                        listOf(
                                            "\$email",
                                            Document("\$toLower", Document("\$trim", Document("input", "\$email"))),
                                        ),
                                    ),
                                ),
                            ),
                            Document("\$project", Document("_id", 1)),
                            Document("\$limit", 1),
                        ),
                    ).first()
            if (notNormalized != null) {
                fail(id, "users collection contains non-normalized emails")
            }
        }
    }

    private class V002UserCredentials : MongoSchemaMigration {
        override val id: String = V002_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V001_ID)
            if (!collectionExists(database, USERS_COLLECTION)) {
                fail(id, "collection $USERS_COLLECTION is missing")
            }
            val alreadyApplied = ensureOrRequireCollection(database, id, CREDENTIALS_COLLECTION)
            val credentials = database.getCollection(CREDENTIALS_COLLECTION)
            verifyIdIndex(credentials)
            validateDocuments(credentials)
            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied) MigrationOutcome.ALREADY_APPLIED else MigrationOutcome.APPLIED
        }

        private fun verifyIdIndex(credentials: MongoCollection<Document>) {
            val idIndex = credentials.listIndexes().toList().find { it.getString("name") == "_id_" }
            val idKey = idIndex?.get("key") as? Document
            if (idKey == null || idKey.size != 1 || idKey.intValue("_id") != 1) {
                fail(id, "missing or invalid MongoDB _id_ index on $CREDENTIALS_COLLECTION")
            }
        }

        private fun validateDocuments(credentials: MongoCollection<Document>) {
            val invalid =
                credentials
                    .find(
                        Document(
                            "\$or",
                            invalidUuidChecks("_id") +
                                listOf(
                                    notType("passwordHash", "string"),
                                    Document("passwordHash", BLANK_REGEX.toPattern()),
                                ),
                        ),
                    ).projection(Projections.include("_id"))
                    .first()
            if (invalid != null) {
                fail(id, "$CREDENTIALS_COLLECTION contains invalid documents")
            }
        }
    }

    private class V003AuthSessions : MongoSchemaMigration {
        override val id: String = V003_ID

        private data class IndexSpec(
            val field: String,
            val name: String,
            val unique: Boolean = false,
            val ttlSeconds: Long? = null,
        )

        private val specs =
            listOf(
                IndexSpec("currentTokenHash", SESSIONS_CURRENT_INDEX, unique = true),
                IndexSpec("usedTokenHashes", SESSIONS_USED_INDEX),
                IndexSpec("absoluteExpiresAt", SESSIONS_TTL_INDEX, ttlSeconds = 0L),
            )

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V002_ID)
            val alreadyApplied = ensureOrRequireCollection(database, id, SESSIONS_COLLECTION)
            validateCollectionCollation(database)
            val sessions = database.getCollection(SESSIONS_COLLECTION)
            validateDocuments(sessions)

            val missing = validateIndexes(sessions.listIndexes().toList(), allowMissing = true)
            for (spec in missing) {
                val options = IndexOptions().name(spec.name)
                if (spec.unique) options.unique(true)
                if (spec.ttlSeconds != null) options.expireAfter(spec.ttlSeconds, TimeUnit.SECONDS)
                sessions.createIndex(Document(spec.field, 1), options)
            }
            validateIndexes(sessions.listIndexes().toList(), allowMissing = false)

            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied && missing.isEmpty()) {
                MigrationOutcome.ALREADY_APPLIED
            } else {
                MigrationOutcome.APPLIED
            }
        }

        private fun validateCollectionCollation(database: MongoDatabase) {
            val info =
                database
                    .listCollections()
                    .filter(Filters.eq("name", SESSIONS_COLLECTION))
                    .first()
            val options = info?.get("options") as? Document
            val collation = options?.get("collation") as? Document
            if (collation != null && collation.getString("locale") != "simple") {
                fail(id, "conflicting index definition: $SESSIONS_COLLECTION collation")
            }
        }

        private fun validateDocuments(sessions: MongoCollection<Document>) {
            val checks =
                invalidUuidChecks("_id") +
                    invalidUuidChecks("userId") +
                    listOf(
                        Document("status", Document("\$nin", listOf("ACTIVE", "REVOKED"))),
                        notType("currentTokenHash", "string"),
                        notPattern("currentTokenHash", HASH_REGEX),
                        notType("usedTokenHashes", "array"),
                        notType("createdAt", "date"),
                        notType("lastUsedAt", "date"),
                        notType("absoluteExpiresAt", "date"),
                        notType("idleExpiresAt", "date"),
                    )
            if (sessions.find(Document("\$or", checks)).projection(Projections.include("_id")).first() != null) {
                fail(id, "$SESSIONS_COLLECTION contains invalid documents")
            }
        }

        private fun validateIndexes(
            indexes: List<Document>,
            allowMissing: Boolean,
        ): List<IndexSpec> {
            val missing = findMissingSpecs(indexes, allowMissing)
            val knownNames = specs.map { it.name }.toSet()
            val knownFields = specs.map { it.field }.toSet()
            val unexpected =
                indexes.find { index ->
                    val name = index.getString("name")
                    name != "_id_" && name !in knownNames && isUnexpectedConstraint(index, knownFields)
                }
            if (unexpected != null) {
                fail(id, "conflicting index definition: unexpected constraint (${unexpected.getString("name")})")
            }
            return missing
        }

        private fun findMissingSpecs(
            indexes: List<Document>,
            allowMissing: Boolean,
        ): List<IndexSpec> {
            val missing = mutableListOf<IndexSpec>()
            for (spec in specs) {
                val found = indexes.find { it.getString("name") == spec.name }
                if (found == null && allowMissing) {
                    missing += spec
                } else if (found == null || !matchesSpec(found, spec)) {
                    fail(id, "conflicting index definition: ${spec.name}")
                }
            }
            return missing
        }

        private fun isUnexpectedConstraint(
            index: Document,
            knownFields: Set<String>,
        ): Boolean {
            val key = index["key"] as? Document
            val singleKnownField = key != null && key.size == 1 && key.keys.first() in knownFields
            val hasConstraintFlag =
                index.getBoolean("unique", false) ||
                    index.getBoolean("prepareUnique", false) ||
                    index.containsKey("expireAfterSeconds")
            return hasConstraintFlag || singleKnownField
        }

        private fun matchesSpec(
            index: Document,
            spec: IndexSpec,
        ): Boolean {
            val key = index["key"] as? Document ?: return false
            return key.size == 1 &&
                key.intValue(spec.field) == 1 &&
                hasStandardIndexOptions(index, unique = spec.unique, ttlSeconds = spec.ttlSeconds)
        }
    }

    private class V004AuthSessionsUserIndex : MongoSchemaMigration {
        override val id: String = V004_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V003_ID)
            val alreadyApplied =
                requireExistingCollection(database, id, SESSIONS_COLLECTION)

            val sessions = database.getCollection(SESSIONS_COLLECTION)
            validateOptionalMetadata(sessions)
            val existing = checkExistingIndexes(sessions)

            if (existing == null) {
                sessions.createIndex(
                    Document("userId", 1).append("status", 1).append("lastUsedAt", -1),
                    IndexOptions().name(SESSIONS_USER_INDEX),
                )
            }

            val verified = sessions.listIndexes().toList().find { it.getString("name") == SESSIONS_USER_INDEX }
            if (verified == null || !matchesUserIndex(verified)) {
                fail(id, "conflicting index definition: $SESSIONS_USER_INDEX")
            }

            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied && existing != null) {
                MigrationOutcome.ALREADY_APPLIED
            } else {
                MigrationOutcome.APPLIED
            }
        }

        private fun checkExistingIndexes(sessions: MongoCollection<Document>): Document? {
            val indexes = sessions.listIndexes().toList()
            val existing = indexes.find { it.getString("name") == SESSIONS_USER_INDEX }
            if (existing != null && !matchesUserIndex(existing)) {
                fail(id, "conflicting index definition: $SESSIONS_USER_INDEX")
            }
            val sameKey = indexes.find { it.getString("name") != SESSIONS_USER_INDEX && hasUserIndexKey(it) }
            if (sameKey != null) {
                fail(id, "conflicting index definition: unexpected same-key index (${sameKey.getString("name")})")
            }
            return existing
        }

        private fun validateOptionalMetadata(sessions: MongoCollection<Document>) {
            val invalid =
                sessions
                    .find(
                        Document(
                            "\$or",
                            listOf(
                                metadataCheck("userAgent", MAX_USER_AGENT_CODE_POINTS),
                                metadataCheck("ipAddress", MAX_IP_ADDRESS_CODE_POINTS),
                            ),
                        ),
                    ).projection(Projections.include("_id"))
                    .first()
            if (invalid != null) {
                fail(id, "$SESSIONS_COLLECTION contains invalid session metadata")
            }
        }

        private fun metadataCheck(
            field: String,
            maxCodePoints: Int,
        ): Document =
            optionalStringCheck(
                field = field,
                invalidStringCondition = Document("\$gt", listOf(Document("\$strLenCP", "\$$field"), maxCodePoints)),
            )

        private fun hasUserIndexKey(index: Document): Boolean {
            val key = index["key"] as? Document ?: return false
            return key.size == USER_STATUS_KEY_FIELDS &&
                key.intValue("userId") == 1 &&
                key.intValue("status") == 1 &&
                key.intValue("lastUsedAt") == -1
        }

        private fun matchesUserIndex(index: Document): Boolean {
            val validKey = hasUserIndexKey(index)
            return validKey && hasStandardIndexOptions(index, unique = false)
        }
    }

    private class V005FeatureModules : MongoSchemaMigration {
        override val id: String = V005_ID

        private data class IndexSpec(
            val name: String,
            val key: Document,
            val unique: Boolean = false,
        )

        private data class CollectionSpec(
            val collection: String,
            val indexes: List<IndexSpec>,
        )

        private val specs =
            listOf(
                CollectionSpec(
                    collection = "feature_groups",
                    indexes =
                        listOf(
                            IndexSpec(
                                "ix_feature_groups_enabled_order",
                                Document("enabled", 1).append("order", 1),
                            ),
                        ),
                ),
                CollectionSpec(
                    collection = "features",
                    indexes =
                        listOf(
                            IndexSpec(
                                "ix_features_group_enabled_order",
                                Document("groupId", 1).append("enabled", 1).append("order", 1),
                            ),
                            IndexSpec(
                                "ix_features_home_enabled_order",
                                Document("showOnHome", 1)
                                    .append("enabled", 1)
                                    .append("homeOrder", 1)
                                    .append("order", 1),
                            ),
                        ),
                ),
                CollectionSpec(
                    collection = "user_feature_permissions",
                    indexes =
                        listOf(
                            IndexSpec(
                                "ux_user_feature_permissions_user_feature",
                                Document("userId", 1).append("featureId", 1),
                                unique = true,
                            ),
                            IndexSpec("ix_user_feature_permissions_feature", Document("featureId", 1)),
                        ),
                ),
                CollectionSpec(
                    collection = "feature_summaries",
                    indexes =
                        listOf(
                            IndexSpec(
                                "ux_feature_summaries_user_feature",
                                Document("userId", 1).append("featureId", 1),
                                unique = true,
                            ),
                            IndexSpec("ix_feature_summaries_feature", Document("featureId", 1)),
                        ),
                ),
            )

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V004_ID)
            val alreadyApplied = isRecorded(database, id)
            var changed = false
            for (entry in specs) {
                if (ensureCollectionAndIndexes(database, entry, alreadyApplied)) {
                    changed = true
                }
            }
            if (!alreadyApplied) {
                recordApplied(database, id)
                changed = true
            }
            return if (alreadyApplied && !changed) MigrationOutcome.ALREADY_APPLIED else MigrationOutcome.APPLIED
        }

        private fun ensureCollectionAndIndexes(
            database: MongoDatabase,
            entry: CollectionSpec,
            alreadyApplied: Boolean,
        ): Boolean {
            val exists = collectionExists(database, entry.collection)
            if (alreadyApplied && !exists) {
                fail(id, "migration recorded but collection ${entry.collection} is missing")
            }
            if (!exists) database.createCollection(entry.collection)
            val collection = database.getCollection(entry.collection)
            var created = false
            for (spec in entry.indexes) {
                if (ensureStandardIndex(id, collection, spec.name, spec.key, spec.unique)) created = true
            }
            return created
        }
    }

    private class V006I18nMessages : MongoSchemaMigration {
        override val id: String = V006_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V005_ID)
            val alreadyApplied = ensureOrRequireCollection(database, id, "i18n_messages")
            var changed = false
            val collection = database.getCollection("i18n_messages")
            val key = Document("system", 1)
            val indexName = "ix_i18n_messages_system"
            if (ensureStandardIndex(id, collection, indexName, key, unique = false)) {
                changed = true
            }
            if (!alreadyApplied) {
                recordApplied(database, id)
                changed = true
            }
            return if (alreadyApplied && !changed) MigrationOutcome.ALREADY_APPLIED else MigrationOutcome.APPLIED
        }
    }

    private class V007AuthSessionsChannel : MongoSchemaMigration {
        override val id: String = V007_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V006_ID)
            val alreadyApplied = requireExistingCollection(database, id, SESSIONS_COLLECTION)
            val sessions = database.getCollection(SESSIONS_COLLECTION)
            validateChannelValues(sessions)
            val key =
                Document("userId", 1)
                    .append("channel", 1)
                    .append("status", 1)
                    .append("lastUsedAt", -1)
            val changed = ensureStandardIndex(id, sessions, SESSIONS_CHANNEL_INDEX, key, unique = false)
            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied && !changed) {
                MigrationOutcome.ALREADY_APPLIED
            } else {
                MigrationOutcome.APPLIED
            }
        }

        private fun validateChannelValues(sessions: MongoCollection<Document>) {
            val invalid =
                sessions
                    .find(
                        optionalStringCheck(
                            field = "channel",
                            invalidStringCondition =
                                Document(
                                    "\$not",
                                    listOf(Document("\$in", listOf("\$channel", listOf("MOBILE", "WEB")))),
                                ),
                        ),
                    ).projection(Projections.include("_id"))
                    .first()
            if (invalid != null) {
                fail(id, "$SESSIONS_COLLECTION contains invalid session channel")
            }
        }
    }

    private class V008UsersAdminIndexes : MongoSchemaMigration {
        override val id: String = V008_ID

        override fun execute(database: MongoDatabase): MigrationOutcome {
            requirePrevious(database, id, V007_ID)
            val alreadyApplied = requireExistingCollection(database, id, USERS_COLLECTION)
            val users = database.getCollection(USERS_COLLECTION)
            val invalid =
                users
                    .find(
                        Document(
                            "\$or",
                            listOf(
                                optionalTypeCheck("enabled", "bool"),
                                optionalTypeCheck("createdAt", "date"),
                                optionalTypeCheck("lastLoginAt", "date"),
                            ),
                        ),
                    ).projection(Projections.include("_id"))
                    .first()
            if (invalid != null) {
                fail(id, "$USERS_COLLECTION contains invalid administrative metadata")
            }
            val key = Document("enabled", 1).append("roles", 1)
            val changed = ensureStandardIndex(id, users, USERS_ADMIN_INDEX, key, unique = false)
            if (!alreadyApplied) {
                recordApplied(database, id)
            }
            return if (alreadyApplied && !changed) {
                MigrationOutcome.ALREADY_APPLIED
            } else {
                MigrationOutcome.APPLIED
            }
        }
    }

    private fun ensureStandardIndex(
        migrationId: String,
        collection: MongoCollection<Document>,
        indexName: String,
        key: Document,
        unique: Boolean,
    ): Boolean {
        val indexes = collection.listIndexes().toList()
        val existing = indexes.find { it.getString("name") == indexName }
        if (existing != null && !matchesIndexSpec(existing, key, unique)) {
            fail(migrationId, "conflicting index definition: $indexName")
        }
        val other = indexes.find { it.getString("name") != indexName && matchesIndexKey(it, key) }
        if (other != null) {
            fail(migrationId, "conflicting index definition: unexpected same-key index (${other.getString("name")})")
        }
        if (existing != null) return false
        collection.createIndex(key, IndexOptions().name(indexName).apply { if (unique) unique(true) })
        val verified = collection.listIndexes().toList().find { it.getString("name") == indexName }
        if (verified == null || !matchesIndexSpec(verified, key, unique)) {
            fail(migrationId, "conflicting index definition: $indexName")
        }
        return true
    }

    private fun matchesIndexKey(
        index: Document,
        expected: Document,
    ): Boolean {
        val actual = index["key"] as? Document ?: return false
        return actual.keys.toList() == expected.keys.toList() &&
            expected.keys.all { k -> actual.intValue(k) == expected.intValue(k) }
    }

    private fun matchesIndexSpec(
        index: Document,
        expected: Document,
        unique: Boolean,
    ): Boolean = matchesIndexKey(index, expected) && hasStandardIndexOptions(index, unique = unique)

    private fun fail(
        migrationId: String,
        reason: String,
    ): Nothing = throw SchemaMigrationException(migrationId, reason)

    private fun collectionExists(
        database: MongoDatabase,
        name: String,
    ): Boolean = database.listCollectionNames().any { it == name }

    private fun ensureOrRequireCollection(
        database: MongoDatabase,
        migrationId: String,
        collectionName: String,
    ): Boolean {
        val exists = collectionExists(database, collectionName)
        val alreadyApplied = isRecorded(database, migrationId)
        if (alreadyApplied && !exists) {
            fail(migrationId, "migration recorded but collection $collectionName is missing")
        }
        if (!exists) {
            database.createCollection(collectionName)
        }
        return alreadyApplied
    }

    private fun isRecorded(
        database: MongoDatabase,
        migrationId: String,
    ): Boolean =
        database
            .getCollection(SCHEMA_MIGRATIONS_COLLECTION)
            .find(Filters.eq("_id", migrationId))
            .first() != null

    private fun requirePrevious(
        database: MongoDatabase,
        currentId: String,
        previousId: String,
    ) {
        if (!isRecorded(database, previousId)) {
            fail(currentId, "migration $previousId must be applied first")
        }
    }

    private fun recordApplied(
        database: MongoDatabase,
        migrationId: String,
    ) {
        database
            .getCollection(SCHEMA_MIGRATIONS_COLLECTION)
            .withWriteConcern(WriteConcern.JOURNALED)
            .updateOne(
                Filters.eq("_id", migrationId),
                Document("\$setOnInsert", Document("appliedAt", Date())),
                UpdateOptions().upsert(true),
            )
    }

    private fun Document.intValue(key: String): Int? = (this[key] as? Number)?.toInt()
}

private val UUID_REGEX =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun requireExistingCollection(
    database: MongoDatabase,
    migrationId: String,
    collectionName: String,
): Boolean {
    val alreadyApplied =
        database
            .getCollection(MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION)
            .find(Filters.eq("_id", migrationId))
            .first() != null
    if (database.listCollectionNames().none { it == collectionName }) {
        val reason =
            if (alreadyApplied) {
                "migration recorded but collection $collectionName is missing"
            } else {
                "collection $collectionName is missing"
            }
        throw SchemaMigrationException(migrationId, reason)
    }
    return alreadyApplied
}

private fun optionalNonNullCheck(
    field: String,
    invalidCondition: Document,
): Document =
    Document(field, Document("\$exists", true))
        .append(
            "\$expr",
            Document(
                "\$and",
                listOf(
                    Document("\$ne", listOf(Document("\$type", "\$$field"), "null")),
                    invalidCondition,
                ),
            ),
        )

private fun optionalStringCheck(
    field: String,
    invalidStringCondition: Document,
): Document =
    optionalNonNullCheck(
        field = field,
        invalidCondition =
            Document(
                "\$cond",
                Document("if", Document("\$eq", listOf(Document("\$type", "\$$field"), "string")))
                    .append("then", invalidStringCondition)
                    .append("else", true),
            ),
    )

private fun optionalTypeCheck(
    field: String,
    expectedType: String,
): Document =
    optionalNonNullCheck(
        field = field,
        invalidCondition = Document("\$ne", listOf(Document("\$type", "\$$field"), expectedType)),
    )

private fun notType(
    field: String,
    bsonType: String,
): Document = Document(field, Document("\$not", Document("\$type", bsonType)))

private fun notPattern(
    field: String,
    regex: Regex,
): Document = Document(field, Document("\$not", regex.toPattern()))

private fun invalidUuidChecks(field: String): List<Document> =
    listOf(
        notType(field, "string"),
        notPattern(field, UUID_REGEX),
    )

private fun hasStandardIndexOptions(
    index: Document,
    unique: Boolean,
    ttlSeconds: Long? = null,
): Boolean {
    val ttl = (index["expireAfterSeconds"] as? Number)?.toLong()
    val collation = index["collation"] as? Document
    return index.getBoolean("unique", false) == unique &&
        !index.getBoolean("sparse", false) &&
        !index.getBoolean("hidden", false) &&
        !index.getBoolean("prepareUnique", false) &&
        !index.containsKey("partialFilterExpression") &&
        ttl == ttlSeconds &&
        (collation == null || collation.getString("locale") == "simple")
}
