package br.com.brunno.shared.persistence

import br.com.brunno.support.MongoIntegrationTestProfile
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import com.mongodb.client.model.IndexOptions
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import jakarta.inject.Inject
import org.bson.Document
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@QuarkusTest
@TestProfile(MongoIntegrationTestProfile::class)
@Tag("mongodb-integration")
class MongoSchemaMigrationRunnerIntegrationTest {
    @Inject
    lateinit var mongoClient: MongoClient

    @ConfigProperty(name = "quarkus.mongodb.database")
    lateinit var baseDatabaseName: String

    private fun withDisposableDatabase(block: (com.mongodb.client.MongoDatabase) -> Unit) {
        val suffix =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(12)
        val db = mongoClient.getDatabase("${baseDatabaseName}_mig_$suffix")
        try {
            block(db)
        } finally {
            db.drop()
        }
    }

    @Test
    fun `applies V001 through V008 on empty database and is idempotent on rerun`() {
        withDisposableDatabase { db ->
            val runner = MongoSchemaMigrationRunner()

            val first = runner.run(db)
            assertEquals(
                mapOf(
                    "V001__users_email_unique" to MigrationOutcome.APPLIED,
                    "V002__user_credentials" to MigrationOutcome.APPLIED,
                    "V003__auth_sessions" to MigrationOutcome.APPLIED,
                    "V004__auth_sessions_user_index" to MigrationOutcome.APPLIED,
                    "V005__feature_modules" to MigrationOutcome.APPLIED,
                    "V006__i18n_messages" to MigrationOutcome.APPLIED,
                    "V007__auth_sessions_channel" to MigrationOutcome.APPLIED,
                    "V008__users_admin_indexes" to MigrationOutcome.APPLIED,
                ),
                first,
            )

            val second = runner.run(db)
            assertTrue(second.values.all { it == MigrationOutcome.ALREADY_APPLIED })
            assertEquals(8L, db.getCollection(MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION).countDocuments())
            assertEquals(0L, db.getCollection(MongoSchemaMigrationLock.LOCK_COLLECTION).countDocuments())
        }
    }

    @Test
    fun `verifies pre-migrated database without altering existing documents`() {
        val preMigrated = mongoClient.getDatabase(baseDatabaseName)
        val result = MongoSchemaMigrationRunner().run(preMigrated)
        assertTrue(result.values.all { it == MigrationOutcome.ALREADY_APPLIED })
    }

    @Test
    fun `serializes concurrent startup migrations with distributed lock`() {
        withDisposableDatabase { db ->
            val threads = 4
            val start = CountDownLatch(threads)
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val futures =
                    List(threads) {
                        pool.submit {
                            start.countDown()
                            start.await()
                            MongoSchemaMigrationRunner().run(db)
                        }
                    }
                pool.shutdown()
                assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
                futures.forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }

            assertEquals(8L, db.getCollection(MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION).countDocuments())
            assertEquals(0L, db.getCollection(MongoSchemaMigrationLock.LOCK_COLLECTION).countDocuments())
        }
    }

    @Test
    fun `fails closed on conflicting index definition`() {
        withDisposableDatabase { db ->
            db.createCollection("users")
            db.getCollection("users").createIndex(Document("email", 1), IndexOptions().name("wrong_email_index"))

            val error = assertThrows(SchemaMigrationException::class.java) { MongoSchemaMigrationRunner().run(db) }
            assertEquals("V001__users_email_unique", error.migrationId)
            assertTrue(error.reason.contains("conflicting email index"))
        }
    }

    @Test
    fun `fails closed on invalid session metadata in V004 and lock timeout`() {
        withDisposableDatabase { db ->
            val runner = MongoSchemaMigrationRunner()
            runner.run(db)

            db.getCollection("auth_sessions").insertOne(
                Document("_id", UUID.randomUUID().toString())
                    .append("userId", UUID.randomUUID().toString())
                    .append("status", "ACTIVE")
                    .append("currentTokenHash", "a".repeat(64))
                    .append("usedTokenHashes", emptyList<String>())
                    .append("createdAt", java.util.Date())
                    .append("lastUsedAt", java.util.Date())
                    .append("absoluteExpiresAt", java.util.Date(System.currentTimeMillis() + 60_000L))
                    .append("idleExpiresAt", java.util.Date(System.currentTimeMillis() + 60_000L))
                    .append("userAgent", 12345),
            )

            val metaError = assertThrows(SchemaMigrationException::class.java) { runner.run(db) }
            assertEquals("V004__auth_sessions_user_index", metaError.migrationId)
            assertTrue(metaError.reason.contains("invalid session metadata"))

            // Hold an active lock and confirm a short timeout fails closed.
            db.getCollection(MongoSchemaMigrationLock.LOCK_COLLECTION).insertOne(
                Document("_id", MongoSchemaMigrationLock.LOCK_DOCUMENT_ID)
                    .append("ownerId", "other-replica")
                    .append("acquiredAt", java.util.Date())
                    .append("expiresAt", java.util.Date(System.currentTimeMillis() + 60_000L)),
            )
            val shortLockRunner =
                MongoSchemaMigrationRunner(
                    lock =
                        MongoSchemaMigrationLock(
                            waitTimeout = Duration.ofMillis(200),
                            pollIntervalMillis = 50L,
                        ),
                )
            val lockError = assertThrows(SchemaMigrationException::class.java) { shortLockRunner.run(db) }
            assertEquals("lock", lockError.migrationId)
            assertTrue(lockError.reason.contains("timed out"))
        }
    }

    @Test
    fun `fails closed on broken migration order`() {
        withDisposableDatabase { db ->
            db.getCollection(MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION).insertOne(
                Document("_id", "V001__users_email_unique").append("appliedAt", java.util.Date()),
            )
            db.createCollection("users")

            val missingIndexError =
                assertThrows(SchemaMigrationException::class.java) { MongoSchemaMigrationRunner().run(db) }
            assertEquals("V001__users_email_unique", missingIndexError.migrationId)
            assertTrue(missingIndexError.reason.contains("ux_users_email"))

            val outOfOrder =
                MongoSchemaMigrationRunner(migrations = listOf(MongoSchemaMigrations.all()[2]))
            val orderError = assertThrows(SchemaMigrationException::class.java) { outOfOrder.run(db) }
            assertEquals("V003__auth_sessions", orderError.migrationId)
            assertTrue(orderError.reason.contains("V002__user_credentials"))
        }
    }

    @Test
    fun `recovers expired distributed lock lease and applies migrations`() {
        withDisposableDatabase { db ->
            val expired = java.util.Date(System.currentTimeMillis() - 5_000L)
            db.getCollection(MongoSchemaMigrationLock.LOCK_COLLECTION).insertOne(
                Document("_id", MongoSchemaMigrationLock.LOCK_DOCUMENT_ID)
                    .append("ownerId", "crashed-replica")
                    .append("acquiredAt", expired)
                    .append("expiresAt", expired),
            )

            val result = MongoSchemaMigrationRunner().run(db)
            assertTrue(result.values.all { it == MigrationOutcome.APPLIED })
            assertEquals(8L, db.getCollection(MongoSchemaMigrations.SCHEMA_MIGRATIONS_COLLECTION).countDocuments())
            assertEquals(0L, db.getCollection(MongoSchemaMigrationLock.LOCK_COLLECTION).countDocuments())
        }
    }

    @Test
    fun `fails closed on unreachable MongoDB without leaking credentials`() {
        val uri =
            "mongodb://test-user:super-secret-pass@127.0.0.1:1/" +
                "?directConnection=true&serverSelectionTimeoutMS=500&connectTimeoutMS=500"
        MongoClients.create(uri).use { unreachable ->
            val error =
                assertThrows(SchemaMigrationException::class.java) {
                    MongoSchemaMigrationRunner().run(unreachable.getDatabase("${baseDatabaseName}_unreachable"))
                }
            assertEquals("lock", error.migrationId)
            assertNull(error.cause)
            assertFalse(error.reason.contains("super-secret-pass"))
            assertFalse(error.reason.contains("test-user"))
            assertFalse(error.reason.contains("mongodb://"))
        }
    }

    @Test
    fun `V008 accepts legacy and null admin fields and rejects invalid BSON types including arrays`() {
        withDisposableDatabase { db ->
            fun baseUser(
                id: String,
                email: String,
            ): Document =
                Document("_id", id)
                    .append("name", "User")
                    .append("email", email)
                    .append("roles", listOf("USER"))

            // Apply V001..V007 first so V008 validates pre-existing malformed documents before indexing.
            MongoSchemaMigrationRunner(migrations = MongoSchemaMigrations.all().dropLast(1)).run(db)
            val runner = MongoSchemaMigrationRunner()
            val users = db.getCollection("users")

            val badArrayId = UUID.randomUUID().toString()
            users.insertOne(baseUser(badArrayId, "badarray@example.test").append("enabled", listOf(null)))
            assertEquals(
                "V008__users_admin_indexes",
                assertThrows(SchemaMigrationException::class.java) { runner.run(db) }.migrationId,
            )
            users.deleteOne(Document("_id", badArrayId))

            users.insertOne(baseUser(UUID.randomUUID().toString(), "legacy@example.test"))
            users.insertOne(
                baseUser(UUID.randomUUID().toString(), "nullmeta@example.test")
                    .append("enabled", null)
                    .append("createdAt", null)
                    .append("lastLoginAt", null),
            )
            assertEquals(MigrationOutcome.APPLIED, runner.run(db)["V008__users_admin_indexes"])
            assertEquals(MigrationOutcome.ALREADY_APPLIED, runner.run(db)["V008__users_admin_indexes"])

            val badEnabledId = UUID.randomUUID().toString()
            users.insertOne(baseUser(badEnabledId, "badenabled@example.test").append("enabled", "true"))
            assertEquals(
                "V008__users_admin_indexes",
                assertThrows(SchemaMigrationException::class.java) { runner.run(db) }.migrationId,
            )
            users.deleteOne(Document("_id", badEnabledId))

            val badDateId = UUID.randomUUID().toString()
            users.insertOne(baseUser(badDateId, "baddate@example.test").append("createdAt", listOf(null)))
            assertEquals(
                "V008__users_admin_indexes",
                assertThrows(SchemaMigrationException::class.java) { runner.run(db) }.migrationId,
            )
        }
    }
}
