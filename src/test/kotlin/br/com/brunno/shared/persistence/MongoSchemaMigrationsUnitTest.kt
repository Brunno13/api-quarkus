package br.com.brunno.shared.persistence

import com.mongodb.MongoCommandException
import com.mongodb.MongoTimeoutException
import com.mongodb.ServerAddress
import com.mongodb.client.AggregateIterable
import com.mongodb.client.FindIterable
import com.mongodb.client.ListCollectionNamesIterable
import com.mongodb.client.ListCollectionsIterable
import com.mongodb.client.ListIndexesIterable
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoCursor
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.IndexOptions
import jakarta.inject.Provider
import org.bson.BsonDocument
import org.bson.BsonInt32
import org.bson.BsonString
import org.bson.Document
import org.bson.conversions.Bson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

class MongoSchemaMigrationsUnitTest {
    @Test
    fun `applies V001 through V007 on empty database and is idempotent on rerun`() {
        val fake = FakeMongoState()
        val runner = MongoSchemaMigrationRunner(lock = noOpLock())

        val first = runner.run(fake.database)
        assertEquals(MigrationOutcome.APPLIED, first["V001__users_email_unique"])
        assertEquals(MigrationOutcome.APPLIED, first["V002__user_credentials"])
        assertEquals(MigrationOutcome.APPLIED, first["V003__auth_sessions"])
        assertEquals(MigrationOutcome.APPLIED, first["V004__auth_sessions_user_index"])
        assertEquals(MigrationOutcome.APPLIED, first["V005__feature_modules"])
        assertEquals(MigrationOutcome.APPLIED, first["V006__i18n_messages"])
        assertEquals(MigrationOutcome.APPLIED, first["V007__auth_sessions_channel"])

        val second = runner.run(fake.database)
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V001__users_email_unique"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V002__user_credentials"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V003__auth_sessions"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V004__auth_sessions_user_index"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V005__feature_modules"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V006__i18n_messages"])
        assertEquals(MigrationOutcome.ALREADY_APPLIED, second["V007__auth_sessions_channel"])
    }

    @Test
    fun `V001 rejects missing collection when recorded, conflicting email index, and invalid email`() {
        val missing = FakeMongoState().apply { recorded += "V001__users_email_unique" }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[0].execute(missing.database)
        }
        assertFalse("users" in missing.collections)

        val badIndex =
            FakeMongoState().apply {
                collections += "users"
                indexes.getOrPut("users") { mutableListOf() }.add(
                    Document("name", "ux_users_email")
                        .append("key", Document("email", 1))
                        .append("unique", false),
                )
            }
        val indexError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[0].execute(badIndex.database)
            }
        assertTrue(indexError.reason.contains("conflicting index"))

        val badEmail =
            FakeMongoState().apply {
                collections += "users"
                invalidFindHits["users"] = Document("_id", "u1")
            }
        val emailError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[0].execute(badEmail.database)
            }
        assertTrue(emailError.reason.contains("email"))

        val nonNormalizedEmail =
            FakeMongoState().apply {
                collections += "users"
                aggregateHits["users"] = Document("_id", "u1")
            }
        val normError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[0].execute(nonNormalizedEmail.database)
            }
        assertTrue(normError.reason.contains("non-normalized"))
    }

    @Test
    fun `V002 rejects missing V001 prerequisite and invalid credential documents`() {
        val noPrereq = FakeMongoState()
        val prereqError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[1].execute(noPrereq.database)
            }
        assertTrue(prereqError.reason.contains("V001__users_email_unique"))

        val badCreds =
            FakeMongoState().apply {
                recorded += "V001__users_email_unique"
                collections += "users"
                collections += "user_credentials"
                invalidFindHits["user_credentials"] = Document("_id", "bad")
            }
        val credsError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[1].execute(badCreds.database)
            }
        assertTrue(credsError.reason.contains("user_credentials contains invalid documents"))
    }

    @Test
    fun `V003 rejects missing V002, invalid sessions, conflicting index, and missing TTL`() {
        val noPrereq = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[2].execute(noPrereq.database)
        }

        val badDocs =
            FakeMongoState().apply {
                recorded += "V002__user_credentials"
                collections += "auth_sessions"
                invalidFindHits["auth_sessions"] = Document("_id", "bad")
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[2].execute(badDocs.database)
        }

        val badIndex =
            FakeMongoState().apply {
                recorded += "V002__user_credentials"
                collections += "auth_sessions"
                indexes.getOrPut("auth_sessions") { mutableListOf() }.add(
                    Document("name", "ux_auth_sessions_current_token_hash")
                        .append("key", Document("currentTokenHash", 1))
                        .append("unique", false),
                )
            }
        val indexError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[2].execute(badIndex.database)
            }
        assertTrue(indexError.reason.contains("conflicting index"))

        val unexpectedConstraint =
            FakeMongoState().apply {
                recorded += "V002__user_credentials"
                collections += "auth_sessions"
                indexes.getOrPut("auth_sessions") { mutableListOf() }.add(
                    Document("name", "ux_foreign_constraint")
                        .append("key", Document("otherField", 1))
                        .append("unique", true),
                )
            }
        val unexpectedError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[2].execute(unexpectedConstraint.database)
            }
        assertTrue(unexpectedError.reason.contains("unexpected constraint"))

        val recordedMissingIndex =
            FakeMongoState().apply {
                recorded += "V002__user_credentials"
                recorded += "V003__auth_sessions"
                collections += "auth_sessions"
            }
        assertEquals(
            MigrationOutcome.APPLIED,
            MongoSchemaMigrations.all()[2].execute(recordedMissingIndex.database),
        )
        assertEquals(4, recordedMissingIndex.indexes["auth_sessions"]?.size)
    }

    @Test
    fun `V004 rejects missing V003, missing collection, conflicting index, and invalid metadata`() {
        val noPrereq = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[3].execute(noPrereq.database)
        }

        val noCollection = FakeMongoState().apply { recorded += "V003__auth_sessions" }
        val noCollectionError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[3].execute(noCollection.database)
            }
        assertTrue(noCollectionError.reason.contains("auth_sessions"))

        val badMetadata =
            FakeMongoState().apply {
                recorded += "V003__auth_sessions"
                collections += "auth_sessions"
                invalidFindHits["auth_sessions"] = Document("_id", "s1")
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[3].execute(badMetadata.database)
        }

        val badIndex =
            FakeMongoState().apply {
                recorded += "V003__auth_sessions"
                collections += "auth_sessions"
                indexes.getOrPut("auth_sessions") { mutableListOf() }.add(
                    Document("name", "ix_auth_sessions_user_status_last_used")
                        .append("key", Document("userId", 1).append("status", 1).append("lastUsedAt", -1))
                        .append("unique", true),
                )
            }
        val indexError =
            assertThrows(SchemaMigrationException::class.java) {
                MongoSchemaMigrations.all()[3].execute(badIndex.database)
            }
        assertTrue(indexError.reason.contains("conflicting index"))
    }

    @Test
    fun `lock acquires and releases, retries on duplicate key, and fails on write error or timeout`() {
        val fake = FakeMongoState()
        val fixedClock = Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC)
        val lock =
            MongoSchemaMigrationLock(
                clock = fixedClock,
                leaseDuration = Duration.ofMinutes(1),
                waitTimeout = Duration.ofMillis(200),
                pollIntervalMillis = 5L,
            )

        val result = lock.withLock(fake.database) { "done" }
        assertEquals("done", result)
        assertTrue(fake.lockDeleted)

        // Duplicate key once, then succeed
        fake.lockFailuresBeforeSuccess = 1
        fake.lockDeleted = false
        assertEquals("retried", lock.withLock(fake.database) { "retried" })
        assertTrue(fake.lockDeleted)

        // Non-duplicate command error fails immediately without leaking cause
        fake.lockCommandErrorCode = 13
        val writeError =
            assertThrows(SchemaMigrationException::class.java) {
                lock.withLock(fake.database) { }
            }
        assertTrue(writeError.reason.contains("code=13"))
        assertNull(writeError.cause)
        fake.lockCommandErrorCode = null

        // Connectivity timeout fails closed without leaking cause
        fake.lockTimeoutError = true
        val connError =
            assertThrows(SchemaMigrationException::class.java) {
                lock.withLock(fake.database) { }
            }
        assertTrue(connError.reason.contains("MongoTimeoutException"))
        assertNull(connError.cause)
        fake.lockTimeoutError = false

        // Timeout when another owner holds the lock
        fake.lockHeldByOther = true
        val timeoutLock =
            MongoSchemaMigrationLock(
                clock = Clock.systemUTC(),
                leaseDuration = Duration.ofMinutes(1),
                waitTimeout = Duration.ofMillis(20),
                pollIntervalMillis = 5L,
            )
        val timeoutError =
            assertThrows(SchemaMigrationException::class.java) {
                timeoutLock.withLock(fake.database) { }
            }
        assertTrue(timeoutError.reason.contains("timed out"))
    }

    @Test
    fun `startup skips when disabled, rejects blank database name, and runs when enabled`() {
        var clientAccessed = false
        val fake = FakeMongoState()
        val client =
            Proxy.newProxyInstance(
                MongoClient::class.java.classLoader,
                arrayOf(MongoClient::class.java),
            ) { _, method, _ ->
                if (method.name == "getDatabase") fake.database else error("Unexpected client call: ${method.name}")
            } as MongoClient
        val provider =
            Provider<MongoClient> {
                clientAccessed = true
                client
            }

        MongoSchemaMigrationStartup(provider, "api_quarkus", autoApply = false).runOnStartup()
        assertFalse(clientAccessed)

        MongoSchemaMigrationStartup(
            provider,
            "api_quarkus",
            autoApply = true,
            httpHostEnabled = false,
        ).runOnStartup()
        assertFalse(clientAccessed)

        assertThrows(IllegalArgumentException::class.java) {
            MongoSchemaMigrationStartup(provider, "  ", autoApply = true).runOnStartup()
        }
        assertFalse(clientAccessed)

        MongoSchemaMigrationStartup(provider, "api_quarkus", autoApply = true).runOnStartup()
        assertTrue(clientAccessed)
        assertEquals(8, fake.recorded.size)
    }

    @Test
    fun `V008 rejects missing V007 and conflicting index definitions and runs idempotently`() {
        val noV007 = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[7].execute(noV007.database)
        }

        val state =
            FakeMongoState().apply {
                recorded += "V007__auth_sessions_channel"
                collections += "users"
            }
        assertEquals(MigrationOutcome.APPLIED, MongoSchemaMigrations.all()[7].execute(state.database))
        assertEquals(MigrationOutcome.ALREADY_APPLIED, MongoSchemaMigrations.all()[7].execute(state.database))
        assertTrue("V008__users_admin_indexes" in state.recorded)

        val conflicting =
            FakeMongoState().apply {
                recorded += "V007__auth_sessions_channel"
                collections += "users"
                indexes.getOrPut("users") { mutableListOf() }.add(
                    Document("name", "ix_users_enabled_roles")
                        .append("key", Document("enabled", 1).append("roles", 1))
                        .append("unique", true),
                )
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[7].execute(conflicting.database)
        }
    }

    @Test
    fun `V005 rejects missing V004 and conflicting index definitions`() {
        val noV004 = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[4].execute(noV004.database)
        }

        val conflicting =
            FakeMongoState().apply {
                recorded += "V004__auth_sessions_user_index"
                collections += "feature_groups"
                indexes.getOrPut("feature_groups") { mutableListOf() }.add(
                    Document("name", "ix_feature_groups_enabled_order")
                        .append("key", Document("enabled", 1).append("order", 1))
                        .append("unique", true),
                )
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[4].execute(conflicting.database)
        }
    }

    @Test
    fun `V006 rejects missing V005 and conflicting index definitions`() {
        val noV005 = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[5].execute(noV005.database)
        }

        val conflicting =
            FakeMongoState().apply {
                recorded += "V005__feature_modules"
                collections += "i18n_messages"
                indexes.getOrPut("i18n_messages") { mutableListOf() }.add(
                    Document("name", "ix_i18n_messages_system")
                        .append("key", Document("system", 1))
                        .append("unique", true),
                )
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[5].execute(conflicting.database)
        }
    }

    @Test
    fun `V007 rejects missing V006, missing collection, invalid channel and conflicting index`() {
        val noV006 = FakeMongoState()
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[6].execute(noV006.database)
        }

        val missingCollection = FakeMongoState().apply { recorded += "V006__i18n_messages" }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[6].execute(missingCollection.database)
        }

        val badChannel =
            FakeMongoState().apply {
                recorded += "V006__i18n_messages"
                collections += "auth_sessions"
                invalidFindHits["auth_sessions"] = Document("_id", "bad")
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[6].execute(badChannel.database)
        }

        val conflicting =
            FakeMongoState().apply {
                recorded += "V006__i18n_messages"
                collections += "auth_sessions"
                indexes.getOrPut("auth_sessions") { mutableListOf() }.add(
                    Document("name", "ix_auth_sessions_user_channel_status_last_used")
                        .append(
                            "key",
                            Document("userId", 1)
                                .append("channel", 1)
                                .append("status", 1)
                                .append("lastUsedAt", -1),
                        ).append("unique", true),
                )
            }
        assertThrows(SchemaMigrationException::class.java) {
            MongoSchemaMigrations.all()[6].execute(conflicting.database)
        }
    }

    private fun noOpLock(): MongoSchemaMigrationLock =
        object : MongoSchemaMigrationLock() {
            override fun <T> withLock(
                database: MongoDatabase,
                block: () -> T,
            ): T = block()
        }

    private class FakeMongoState {
        val collections = mutableSetOf<String>()
        val recorded = mutableSetOf<String>()
        val indexes = mutableMapOf<String, MutableList<Document>>()
        val invalidFindHits = mutableMapOf<String, Document>()
        val aggregateHits = mutableMapOf<String, Document>()

        private fun defaultIndexes(name: String): MutableList<Document> =
            indexes.getOrPut(name) {
                mutableListOf(Document("name", "_id_").append("key", Document("_id", 1)))
            }

        var lockFailuresBeforeSuccess = 0
        var lockCommandErrorCode: Int? = null
        var lockTimeoutError = false
        var lockHeldByOther = false
        var lockDeleted = false

        val database: MongoDatabase =
            Proxy.newProxyInstance(
                MongoDatabase::class.java.classLoader,
                arrayOf(MongoDatabase::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getName" -> {
                        "fake_db"
                    }

                    "listCollectionNames" -> {
                        mongoIterable(collections.toList())
                    }

                    "listCollections" -> {
                        listCollectionsProxy()
                    }

                    "createCollection" -> {
                        collections += args[0] as String
                        null
                    }

                    "getCollection" -> {
                        collectionProxy(args[0] as String)
                    }

                    else -> {
                        error("Unexpected MongoDatabase call: ${method.name}")
                    }
                }
            } as MongoDatabase

        @Suppress("UNCHECKED_CAST")
        private fun collectionProxy(name: String): MongoCollection<Document> =
            Proxy.newProxyInstance(
                MongoCollection::class.java.classLoader,
                arrayOf(MongoCollection::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "withWriteConcern" -> {
                        proxy
                    }

                    "find" -> {
                        findIterableProxy(name, args?.firstOrNull() as? Bson)
                    }

                    "aggregate" -> {
                        aggregateIterableProxy(name)
                    }

                    "listIndexes" -> {
                        listIndexesProxy(defaultIndexes(name))
                    }

                    "createIndex" -> {
                        handleCreateIndex(name, args[0] as Document, args.getOrNull(1) as? IndexOptions)
                    }

                    "updateOne" -> {
                        handleUpdateOne(name, args[0] as Bson)
                    }

                    "findOneAndReplace" -> {
                        handleLockAcquire(args[1] as Document)
                    }

                    "deleteOne" -> {
                        if (name == MongoSchemaMigrationLock.LOCK_COLLECTION) lockDeleted = true
                        null
                    }

                    else -> {
                        error("Unexpected MongoCollection($name) call: ${method.name}")
                    }
                }
            } as MongoCollection<Document>

        private fun handleCreateIndex(
            name: String,
            keys: Document,
            opts: IndexOptions?,
        ): String {
            val doc = Document("key", keys).append("name", opts?.name ?: "idx")
            if (opts?.isUnique == true) doc.append("unique", true)
            val ttl = opts?.getExpireAfter(java.util.concurrent.TimeUnit.SECONDS)
            if (ttl != null) doc.append("expireAfterSeconds", ttl)
            defaultIndexes(name).add(doc)
            return opts?.name ?: "idx"
        }

        private fun handleUpdateOne(
            name: String,
            filter: Bson,
        ): Any? {
            if (name == MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION) {
                recorded += filter.toBsonDocument().getString("_id").value
            }
            return null
        }

        private fun handleLockAcquire(candidate: Document): Document? {
            nextLockError()?.let { throw it }
            if (lockHeldByOther) {
                return Document("_id", MongoSchemaMigrationLock.LOCK_DOCUMENT_ID).append("ownerId", "other")
            }
            return Document(candidate).append("acquiredAt", Date())
        }

        private fun nextLockError(): RuntimeException? =
            when {
                lockTimeoutError -> {
                    MongoTimeoutException("Timed out connecting to mongodb://secret@host")
                }

                lockCommandErrorCode != null -> {
                    commandError(lockCommandErrorCode!!, "command failed")
                }

                lockFailuresBeforeSuccess > 0 -> {
                    lockFailuresBeforeSuccess--
                    commandError(11000, "E11000 duplicate key error")
                }

                else -> {
                    null
                }
            }

        private fun commandError(
            code: Int,
            message: String,
        ): MongoCommandException =
            MongoCommandException(
                BsonDocument("ok", BsonInt32(0))
                    .append("code", BsonInt32(code))
                    .append("errmsg", BsonString(message)),
                ServerAddress(),
            )

        @Suppress("UNCHECKED_CAST")
        private fun findIterableProxy(
            collectionName: String,
            filter: Bson?,
        ): FindIterable<Document> =
            Proxy.newProxyInstance(
                FindIterable::class.java.classLoader,
                arrayOf(FindIterable::class.java),
            ) { proxy, method, _ ->
                when (method.name) {
                    "projection", "limit" -> {
                        proxy
                    }

                    "first" -> {
                        if (collectionName == MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION) {
                            val id = filter?.toBsonDocument()?.getString("_id")?.value
                            if (id != null && id in recorded) Document("_id", id) else null
                        } else {
                            invalidFindHits[collectionName]
                        }
                    }

                    else -> {
                        error("Unexpected FindIterable call: ${method.name}")
                    }
                }
            } as FindIterable<Document>

        @Suppress("UNCHECKED_CAST")
        private fun aggregateIterableProxy(collectionName: String): AggregateIterable<Document> =
            Proxy.newProxyInstance(
                AggregateIterable::class.java.classLoader,
                arrayOf(AggregateIterable::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "first" -> aggregateHits[collectionName]
                    else -> error("Unexpected AggregateIterable call: ${method.name}")
                }
            } as AggregateIterable<Document>

        @Suppress("UNCHECKED_CAST")
        private fun listCollectionsProxy(): ListCollectionsIterable<Document> =
            Proxy.newProxyInstance(
                ListCollectionsIterable::class.java.classLoader,
                arrayOf(ListCollectionsIterable::class.java),
            ) { proxy, method, _ ->
                when (method.name) {
                    "filter" -> proxy
                    "first" -> Document("name", "auth_sessions")
                    else -> error("Unexpected ListCollectionsIterable call: ${method.name}")
                }
            } as ListCollectionsIterable<Document>

        @Suppress("UNCHECKED_CAST")
        private fun listIndexesProxy(items: List<Document>): ListIndexesIterable<Document> =
            Proxy.newProxyInstance(
                ListIndexesIterable::class.java.classLoader,
                arrayOf(ListIndexesIterable::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "iterator" -> cursorProxy(items)
                    "into" -> items
                    else -> error("Unexpected ListIndexesIterable call: ${method.name}")
                }
            } as ListIndexesIterable<Document>

        private fun mongoIterable(items: List<String>): ListCollectionNamesIterable =
            Proxy.newProxyInstance(
                ListCollectionNamesIterable::class.java.classLoader,
                arrayOf(ListCollectionNamesIterable::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "iterator" -> cursorProxy(items)
                    else -> error("Unexpected ListCollectionNamesIterable call: ${method.name}")
                }
            } as ListCollectionNamesIterable

        @Suppress("UNCHECKED_CAST")
        private fun <T> cursorProxy(items: List<T>): MongoCursor<T> {
            val iter = items.iterator()
            return Proxy.newProxyInstance(
                MongoCursor::class.java.classLoader,
                arrayOf(MongoCursor::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "hasNext" -> iter.hasNext()
                    "next" -> iter.next()
                    "close" -> null
                    else -> error("Unexpected MongoCursor call: ${method.name}")
                }
            } as MongoCursor<T>
        }
    }
}
