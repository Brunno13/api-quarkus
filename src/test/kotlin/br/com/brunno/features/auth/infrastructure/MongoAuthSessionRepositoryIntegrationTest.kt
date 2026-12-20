package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.support.MongoIntegrationTestProfile
import com.mongodb.MongoException
import com.mongodb.client.MongoClient
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import jakarta.inject.Inject
import org.bson.Document
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@QuarkusTest
@TestProfile(MongoIntegrationTestProfile::class)
@Tag("mongodb-integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MongoAuthSessionRepositoryIntegrationTest {
    @Inject
    lateinit var mongoClient: MongoClient

    @ConfigProperty(name = "quarkus.mongodb.database")
    lateinit var databaseName: String

    private lateinit var repository: MongoAuthSessionRepository

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000123")

    // Keep even the one-second fixtures ahead of the server TTL monitor. Advance logical time in tests.
    private val now = Instant.ofEpochMilli(System.currentTimeMillis()).plusSeconds(3600)
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)
    private val hashC = "c".repeat(64)

    @BeforeEach
    fun setUp() {
        repository = MongoAuthSessionRepository(mongoClient, databaseName)
        // Isolate each test while preserving the migration indexes.
        sessions().deleteMany(Document())
    }

    @AfterAll
    fun dropCollection() {
        // Integration databases are disposable; never leave session material behind.
        sessions().deleteMany(Document())
    }

    private fun sessions() =
        mongoClient
            .getDatabase(databaseName)
            .getCollection(MongoAuthSessionRepository.COLLECTION_NAME)

    @Test
    fun `creates and retrieves a session by id`() {
        val session = newSession(hashA)

        val created = repository.create(session)
        val found = repository.findById(session.id)

        assertEquals(created.id, found?.id)
        assertEquals(userId, found?.userId)
        assertEquals(AuthSessionStatus.ACTIVE, found?.status)
        assertEquals(hashA, found?.currentTokenHash)
        assertTrue(found!!.usedTokenHashes.isEmpty())
        assertEquals(now, found.createdAt)
        assertEquals(now.plusSeconds(60), found.absoluteExpiresAt)
    }

    @Test
    fun `finds sessions by current and used token hash`() {
        val session = repository.create(newSession(hashA))

        assertEquals(session.id, repository.findByTokenHash(hashA)?.id)
        assertNull(repository.findByTokenHash(hashB))

        repository.rotateCurrentTokenHash(session.id, hashA, hashB, now.plusSeconds(1), now.plusSeconds(61))
        // The consumed hash still resolves the session for reuse detection.
        assertEquals(session.id, repository.findByTokenHash(hashA)?.id)
        assertEquals(session.id, repository.findByTokenHash(hashB)?.id)
    }

    @Test
    fun `rotation consumes the expected hash and slides the idle deadline`() {
        val session = repository.create(newSession(hashA, absoluteTtlSeconds = 3600, idleTtlSeconds = 600))
        val at = now.plusSeconds(30)

        val rotated =
            repository.rotateCurrentTokenHash(
                session.id,
                hashA,
                hashB,
                at,
                at.plusSeconds(600),
            )

        assertEquals(hashB, rotated?.currentTokenHash)
        assertEquals(setOf(hashA), rotated?.usedTokenHashes)
        assertEquals(at, rotated?.lastUsedAt)
        assertEquals(at.plusSeconds(600), rotated?.idleExpiresAt)
        assertEquals(now.plusSeconds(3600), rotated?.absoluteExpiresAt)
    }

    @Test
    fun `rotation fails when the expected hash is not current`() {
        val session = repository.create(newSession(hashA))

        assertNull(repository.rotateCurrentTokenHash(session.id, hashB, hashC, now, now.plusSeconds(60)))

        val stored = repository.findById(session.id)
        assertEquals(hashA, stored?.currentTokenHash)
        assertTrue(stored!!.usedTokenHashes.isEmpty())
    }

    @Test
    fun `rotation fails for revoked or expired sessions`() {
        val revoked = repository.create(newSession(hashA))
        repository.revokeIfActive(revoked.id, now)
        assertNull(repository.rotateCurrentTokenHash(revoked.id, hashA, hashB, now, now.plusSeconds(60)))

        val expired = repository.create(newSession(hashB, absoluteTtlSeconds = 1))
        assertNull(repository.rotateCurrentTokenHash(expired.id, hashB, hashC, now.plusSeconds(2), now.plusSeconds(60)))

        val idleExpired = repository.create(newSession(hashC, absoluteTtlSeconds = 3600, idleTtlSeconds = 1))
        assertNull(
            repository.rotateCurrentTokenHash(idleExpired.id, hashC, hashA, now.plusSeconds(2), now.plusSeconds(60)),
        )
    }

    @Test
    fun `concurrent rotations of one token issue exactly one successor`() {
        val session = repository.create(newSession(hashA, absoluteTtlSeconds = 3600, idleTtlSeconds = 600))
        val threads = 8
        val start = CountDownLatch(threads)
        val winners = AtomicInteger()
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures =
                List(threads) { index ->
                    pool.submit {
                        start.countDown()
                        start.await()
                        val result =
                            repository.rotateCurrentTokenHash(
                                session.id,
                                hashA,
                                "d${index.toString().padStart(63, '0')}",
                                now.plusSeconds(1),
                                now.plusSeconds(601),
                            )
                        if (result != null) winners.incrementAndGet()
                    }
                }
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
            // Propagate worker failures instead of hiding them behind nulls.
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, winners.get(), "exactly one concurrent rotation may win")
        val stored = repository.findById(session.id)
        assertEquals(setOf(hashA), stored?.usedTokenHashes)
        assertNotEquals(hashA, stored?.currentTokenHash)
    }

    @Test
    fun `rotation rejects a malformed or repeated hash without mutating the session`() {
        val session = repository.create(newSession(hashA))

        assertThrows(IllegalArgumentException::class.java) {
            repository.rotateCurrentTokenHash(
                session.id,
                hashA,
                "not-a-hash",
                now.plusSeconds(1),
                now.plusSeconds(60),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.rotateCurrentTokenHash(
                session.id,
                hashA,
                hashA,
                now.plusSeconds(1),
                now.plusSeconds(60),
            )
        }

        // The rejected attempts left the session untouched and usable.
        val stored = repository.findById(session.id)
        assertEquals(hashA, stored?.currentTokenHash)
        assertEquals(emptySet<String>(), stored?.usedTokenHashes)

        val rotated =
            repository.rotateCurrentTokenHash(
                session.id,
                hashA,
                hashB,
                now.plusSeconds(1),
                now.plusSeconds(60),
            )
        assertEquals(hashB, rotated?.currentTokenHash)
    }

    @Test
    fun `revocation is atomic and idempotent`() {
        val session = repository.create(newSession(hashA))

        assertTrue(repository.revokeIfActive(session.id, now.plusSeconds(1)))
        assertTrue(!repository.revokeIfActive(session.id, now.plusSeconds(2)))

        val stored = repository.findById(session.id)
        assertEquals(AuthSessionStatus.REVOKED, stored?.status)
        assertEquals(now.plusSeconds(1), stored?.revokedAt)
    }

    @Test
    fun `duplicate current token hash is rejected by the unique index`() {
        repository.create(newSession(hashA))

        val duplicate =
            AuthSession(
                id = UUID.randomUUID(),
                userId = userId,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = hashA,
                usedTokenHashes = emptySet(),
                createdAt = now,
                lastUsedAt = now,
                absoluteExpiresAt = now.plusSeconds(60),
                idleExpiresAt = now.plusSeconds(60),
                revokedAt = null,
            )

        assertThrows(IllegalStateException::class.java) { repository.create(duplicate) }
    }

    @Test
    fun `migration indexes exist on the sessions collection`() {
        repository.create(newSession(hashA))

        val indexes =
            mongoClient
                .getDatabase(databaseName)
                .getCollection(MongoAuthSessionRepository.COLLECTION_NAME)
                .listIndexes()
                .toList()

        val current = indexes.first { it["name"] == "ux_auth_sessions_current_token_hash" }
        assertEquals(true, current["unique"])
        val used = indexes.first { it["name"] == "ix_auth_sessions_used_token_hashes" }
        assertTrue(used["name"] != null)
        val ttl = indexes.first { it["name"] == "ttl_auth_sessions_absolute_expires_at" }
        assertEquals(0, (ttl["expireAfterSeconds"] as Number).toInt())
    }

    @Test
    fun `malformed stored documents fail closed`() {
        repository.create(newSession(hashA))
        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection(MongoAuthSessionRepository.COLLECTION_NAME)
        // A document matching the lookup but violating the date contract must
        // never be coerced into a domain session.
        val corrupted =
            Document("_id", UUID.randomUUID().toString())
                .append("userId", userId.toString())
                .append("status", "ACTIVE")
                .append("currentTokenHash", hashB)
                .append("usedTokenHashes", emptyList<String>())
                .append("createdAt", Date.from(now))
                .append("lastUsedAt", Date.from(now))
                .append("absoluteExpiresAt", "not-a-date")
                .append("idleExpiresAt", Date.from(now.plusSeconds(60)))
        try {
            collection.insertOne(corrupted)
            assertThrows(IllegalArgumentException::class.java) { repository.findByTokenHash(hashB) }
        } finally {
            collection.deleteOne(Document("_id", corrupted["_id"]))
        }
    }

    private fun newSession(
        currentHash: String,
        absoluteTtlSeconds: Long = 60,
        idleTtlSeconds: Long = 60,
    ): AuthSession =
        AuthSession.open(
            userId = userId,
            currentTokenHash = currentHash,
            now = now,
            absoluteExpiresAt = now.plusSeconds(absoluteTtlSeconds),
            idleExpiresAt = now.plusSeconds(idleTtlSeconds),
        )
}
