package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.IssuedAccessToken
import br.com.brunno.features.auth.application.RefreshSessionUseCase
import br.com.brunno.features.auth.application.SessionPolicy
import br.com.brunno.features.auth.application.TokenIssuer
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.support.MongoIntegrationTestProfile
import br.com.brunno.support.TestTokenIssuer
import br.com.brunno.support.TestUserRepository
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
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
        assertEquals(Document("usedTokenHashes", 1), used["key"])
        assertEquals(Document("currentTokenHash", 1), current["key"])
        val ttl = indexes.first { it["name"] == "ttl_auth_sessions_absolute_expires_at" }
        assertEquals(0, (ttl["expireAfterSeconds"] as Number).toInt())
        assertEquals(Document("absoluteExpiresAt", 1), ttl["key"])
        for (index in listOf(current, used, ttl)) {
            assertNull(index["partialFilterExpression"])
            assertTrue(index["sparse"] != true && index["hidden"] != true && index["prepareUnique"] != true)
            assertEquals(index == current, index["unique"] == true)
            assertEquals(index == ttl, index.containsKey("expireAfterSeconds"))
            val collation = index["collation"] as? Document
            assertTrue(collation == null || collation["locale"] == "simple")
        }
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

    @Test
    fun `historical successor cannot corrupt a session`() {
        checkRejectedUpdate(hashA, now.plusSeconds(2), now.plusSeconds(40))
    }

    @Test
    fun `clock rollback cannot move last use backwards`() {
        checkRejectedUpdate(hashC, now, now.plusSeconds(40))
    }

    @Test
    fun `idle deadline must follow rotation at BSON precision`() {
        val at = now.plusSeconds(2)
        for (deadline in listOf(at.minusMillis(1), at, at.plusNanos(1))) {
            checkRejectedUpdate(hashC, at, deadline)
        }
    }

    @Test
    fun `expiration or concurrent logout after lookup leaves the document intact`() {
        checkRejectedUpdate(hashC, now.plusSeconds(60), now.plusSeconds(120))
        checkRejectedUpdate(hashC, now.plusSeconds(2), now.plusSeconds(40), revoke = true)
    }

    private fun checkRejectedUpdate(
        successor: String,
        at: Instant,
        deadline: Instant,
        revoke: Boolean = false,
    ) {
        sessions().deleteMany(Document())
        val id = repository.create(newSession(hashA)).id
        val end = now.plusSeconds(60)
        checkNotNull(repository.rotateCurrentTokenHash(id, hashA, hashB, now.plusSeconds(1), end))
        val other = MongoAuthSessionRepository(mongoClient, databaseName)
        checkNotNull(other.findByTokenHash(hashB))
        if (revoke) assertTrue(repository.revokeIfActive(id, now.plusSeconds(2)))
        val before = sessions().find().first()
        val result = runCatching { other.rotateCurrentTokenHash(id, hashB, successor, at, deadline) }
        assertTrue(before == sessions().find().first(), "rejected rotation changed the BSON document")
        assertNull(result.getOrThrow())
    }

    @Test
    fun `issuer failure leaves the consumed hash revoked in MongoDB`() {
        val generator = RandomRefreshTokenGenerator()
        val issued = generator.generate()
        val user = TestUserRepository.EXISTING_USER
        val session = AuthSession.open(user.id, issued.tokenHash, now, now.plusSeconds(600), now.plusSeconds(300))
        repository.create(session)
        val issuer =
            object : TokenIssuer {
                override fun issue(
                    user: User,
                    sessionId: UUID,
                ): IssuedAccessToken = error("synthetic signing failure")
            }
        val refresh =
            RefreshSessionUseCase(
                repository,
                TestUserRepository(),
                issuer,
                generator,
                SessionPolicy(600, 300),
                Clock.fixed(now, ZoneOffset.UTC),
            )
        assertThrows(IllegalStateException::class.java) { refresh.execute(issued.token) }
        val stored = checkNotNull(repository.findById(session.id))
        assertTrue(issued.tokenHash in stored.usedTokenHashes)
        assertTrue(stored.currentTokenHash != issued.tokenHash)
        val document = checkNotNull(sessions().find().first())
        assertTrue(!document.toJson().contains(issued.token))
        assertEquals(AuthSessionStatus.REVOKED, stored.status)
        assertThrows(InvalidSessionException::class.java) { refresh.execute(issued.token) }
    }

    @Test
    fun `expiration during user lookup does not revoke an unconsumed token`() {
        val generator = RandomRefreshTokenGenerator()
        val issued = generator.generate()
        val user = TestUserRepository.EXISTING_USER
        val session = AuthSession.open(user.id, issued.tokenHash, now, now.plusSeconds(600), now.plusSeconds(300))
        repository.create(session)
        val before = sessions().find().first()
        val clock =
            object : Clock() {
                var at = now

                override fun instant(): Instant = at

                override fun getZone(): ZoneOffset = ZoneOffset.UTC

                override fun withZone(zone: ZoneId): Clock = Clock.fixed(at, zone)
            }
        val users =
            object : UserRepository by TestUserRepository() {
                override fun findById(id: UUID): User {
                    clock.at = session.idleExpiresAt
                    return user
                }
            }
        val refresh =
            RefreshSessionUseCase(
                repository,
                users,
                TestTokenIssuer(),
                generator,
                SessionPolicy(600, 300),
                clock,
            )
        assertThrows(InvalidSessionException::class.java) { refresh.execute(issued.token) }
        assertTrue(before == sessions().find().first(), "expiry was incorrectly treated as replay")
    }

    @Test
    fun `lists active sessions ordered by last use and isolates other users`() {
        val otherUserId = UUID.randomUUID()
        val older =
            repository.create(
                AuthSession.open(
                    userId = userId,
                    currentTokenHash = hashA,
                    now = now,
                    absoluteExpiresAt = now.plusSeconds(3600),
                    idleExpiresAt = now.plusSeconds(600),
                    userAgent = "OlderClient/1.0",
                    ipAddress = "192.0.2.10",
                ),
            )
        val newer =
            repository.create(
                AuthSession.open(
                    userId = userId,
                    currentTokenHash = hashB,
                    now = now.plusSeconds(10),
                    absoluteExpiresAt = now.plusSeconds(3600),
                    idleExpiresAt = now.plusSeconds(600),
                    userAgent = "NewerClient/2.0",
                    ipAddress = "192.0.2.20",
                ),
            )
        val otherUsers =
            repository.create(
                AuthSession.open(
                    userId = otherUserId,
                    currentTokenHash = hashC,
                    now = now.plusSeconds(20),
                    absoluteExpiresAt = now.plusSeconds(3600),
                    idleExpiresAt = now.plusSeconds(600),
                ),
            )
        val revoked = repository.create(newSession("d".repeat(64)))
        assertTrue(repository.revokeIfActive(revoked.id, now.plusSeconds(5)))

        val active = repository.findActiveByUserId(userId, now.plusSeconds(15))
        assertEquals(listOf(newer.id, older.id), active.map { it.id })
        assertEquals("NewerClient/2.0", active[0].userAgent)
        assertEquals("192.0.2.20", active[0].ipAddress)
        assertTrue(active.none { it.id == otherUsers.id || it.id == revoked.id })
    }

    @Test
    fun `bulk revocation respects excludeSessionId and isolates third parties`() {
        val otherUserId = UUID.randomUUID()
        val keep = repository.create(newSession(hashA))
        val target = repository.create(newSession(hashB))
        val thirdParty =
            repository.create(
                AuthSession.open(
                    userId = otherUserId,
                    currentTokenHash = hashC,
                    now = now,
                    absoluteExpiresAt = now.plusSeconds(3600),
                    idleExpiresAt = now.plusSeconds(600),
                ),
            )

        assertEquals(1L, repository.revokeActiveByUserId(userId, excludeSessionId = keep.id, now = now.plusSeconds(5)))
        assertEquals(AuthSessionStatus.ACTIVE, repository.findById(keep.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, repository.findById(target.id)?.status)
        assertEquals(now.plusSeconds(5), repository.findById(target.id)?.revokedAt)
        assertEquals(AuthSessionStatus.ACTIVE, repository.findById(thirdParty.id)?.status)

        assertEquals(1L, repository.revokeActiveByUserId(userId, excludeSessionId = null, now = now.plusSeconds(10)))
        assertEquals(AuthSessionStatus.REVOKED, repository.findById(keep.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, repository.findById(thirdParty.id)?.status)
    }

    @Test
    fun `reads legacy sessions without metadata and updates metadata selectively on rotation`() {
        val id = UUID.randomUUID()
        sessions().insertOne(
            Document("_id", id.toString())
                .append("userId", userId.toString())
                .append("status", AuthSessionStatus.ACTIVE.name)
                .append("currentTokenHash", hashA)
                .append("usedTokenHashes", emptyList<String>())
                .append("createdAt", Date.from(now))
                .append("lastUsedAt", Date.from(now))
                .append("absoluteExpiresAt", Date.from(now.plusSeconds(3600)))
                .append("idleExpiresAt", Date.from(now.plusSeconds(600))),
        )
        val legacy = checkNotNull(repository.findById(id))
        assertNull(legacy.userAgent)
        assertNull(legacy.ipAddress)

        val rotated =
            checkNotNull(
                repository.rotateCurrentTokenHash(
                    id,
                    hashA,
                    hashB,
                    now.plusSeconds(10),
                    now.plusSeconds(610),
                    userAgent = "Device/1.0",
                    ipAddress = "198.51.100.7",
                ),
            )
        assertEquals("Device/1.0", rotated.userAgent)
        assertEquals("198.51.100.7", rotated.ipAddress)

        // Blank/control-only values must preserve previous stored metadata.
        val preserved =
            checkNotNull(
                repository.rotateCurrentTokenHash(
                    id,
                    hashB,
                    hashC,
                    now.plusSeconds(20),
                    now.plusSeconds(620),
                    userAgent = " \u0007 ",
                    ipAddress = "",
                ),
            )
        assertEquals("Device/1.0", preserved.userAgent)
        assertEquals("198.51.100.7", preserved.ipAddress)
    }

    @Test
    fun `findStateById returns lightweight projection for active revoked and missing sessions`() {
        assertNull(repository.findStateById(UUID.randomUUID()))

        val session = repository.create(newSession(hashA, absoluteTtlSeconds = 3600, idleTtlSeconds = 600))
        val activeState = checkNotNull(repository.findStateById(session.id))
        assertEquals(session.id, activeState.id)
        assertEquals(userId, activeState.userId)
        assertEquals(AuthSessionStatus.ACTIVE, activeState.status)
        assertTrue(activeState.isActiveAt(now.plusSeconds(10)))

        assertTrue(repository.revokeIfActive(session.id, now.plusSeconds(15)))
        val revokedState = checkNotNull(repository.findStateById(session.id))
        assertEquals(AuthSessionStatus.REVOKED, revokedState.status)
        assertTrue(!revokedState.isActiveAt(now.plusSeconds(20)))

        val expired = repository.create(newSession(hashB, absoluteTtlSeconds = 3600, idleTtlSeconds = 10))
        val expiredState = checkNotNull(repository.findStateById(expired.id))
        assertTrue(!expiredState.isActiveAt(now.plusSeconds(15)))

        val corruptedId = UUID.randomUUID()
        sessions().insertOne(
            Document("_id", corruptedId.toString())
                .append("userId", userId.toString())
                .append("status", "UNKNOWN_STATUS")
                .append("absoluteExpiresAt", Date.from(now.plusSeconds(60)))
                .append("idleExpiresAt", Date.from(now.plusSeconds(60))),
        )
        try {
            assertThrows(IllegalArgumentException::class.java) { repository.findStateById(corruptedId) }
        } finally {
            sessions().deleteOne(Document("_id", corruptedId.toString()))
        }
    }

    @Test
    fun `isolates active lookup by channel including legacy documents without channel`() {
        val (legacyId, web) = seedLegacyAndWeb()

        assertEquals(
            listOf(legacyId),
            repository
                .findActiveByUserIdAndChannel(userId, AuthSessionChannel.MOBILE, now.plusSeconds(10))
                .map { it.id },
        )
        assertEquals(
            listOf(web.id),
            repository
                .findActiveByUserIdAndChannel(userId, AuthSessionChannel.WEB, now.plusSeconds(10))
                .map { it.id },
        )
        assertEquals(AuthSessionChannel.MOBILE, repository.findStateById(legacyId)?.channel)
        assertEquals(AuthSessionChannel.WEB, repository.findStateById(web.id)?.channel)
    }

    @Test
    fun `isolates rotation by channel and enforces custom maxRotations`() {
        val (legacyId, web) = seedLegacyAndWeb()

        assertNull(
            repository.rotateCurrentTokenHash(
                legacyId,
                hashA,
                hashC,
                now.plusSeconds(10),
                now.plusSeconds(610),
                expectedChannel = AuthSessionChannel.WEB,
            ),
        )
        assertNull(
            repository.rotateCurrentTokenHash(
                web.id,
                hashB,
                hashC,
                now.plusSeconds(10),
                now.plusSeconds(610),
                expectedChannel = AuthSessionChannel.MOBILE,
            ),
        )

        val rotated =
            checkNotNull(
                repository.rotateCurrentTokenHash(
                    web.id,
                    hashB,
                    hashC,
                    now.plusSeconds(10),
                    now.plusSeconds(610),
                    expectedChannel = AuthSessionChannel.WEB,
                    maxRotations = 2,
                ),
            )
        assertEquals(AuthSessionChannel.WEB, rotated.channel)
        val rotated2 =
            checkNotNull(
                repository.rotateCurrentTokenHash(
                    web.id,
                    hashC,
                    "d".repeat(64),
                    now.plusSeconds(11),
                    now.plusSeconds(611),
                    expectedChannel = AuthSessionChannel.WEB,
                    maxRotations = 2,
                ),
            )
        assertEquals(2, rotated2.usedTokenHashes.size)
        assertNull(
            repository.rotateCurrentTokenHash(
                web.id,
                "d".repeat(64),
                "e".repeat(64),
                now.plusSeconds(12),
                now.plusSeconds(612),
                expectedChannel = AuthSessionChannel.WEB,
                maxRotations = 2,
            ),
        )
    }

    @Test
    fun `counts active sessions grouped by channel treating legacy documents as MOBILE`() {
        val (_, web) = seedLegacyAndWeb()
        val countsBefore = repository.countActiveByChannel(now.plusSeconds(10))
        assertEquals(1L, countsBefore[AuthSessionChannel.MOBILE])
        assertEquals(1L, countsBefore[AuthSessionChannel.WEB])

        repository.revokeIfActive(web.id, now.plusSeconds(11))
        val countsAfter = repository.countActiveByChannel(now.plusSeconds(12))
        assertEquals(1L, countsAfter[AuthSessionChannel.MOBILE])
        assertEquals(0L, countsAfter[AuthSessionChannel.WEB])
    }

    private fun seedLegacyAndWeb(): Pair<UUID, AuthSession> {
        val legacyId = UUID.randomUUID()
        sessions().insertOne(
            Document("_id", legacyId.toString())
                .append("userId", userId.toString())
                .append("status", AuthSessionStatus.ACTIVE.name)
                .append("currentTokenHash", hashA)
                .append("usedTokenHashes", emptyList<String>())
                .append("createdAt", Date.from(now))
                .append("lastUsedAt", Date.from(now))
                .append("absoluteExpiresAt", Date.from(now.plusSeconds(3600)))
                .append("idleExpiresAt", Date.from(now.plusSeconds(600))),
        )
        val web =
            repository.create(
                AuthSession.open(
                    userId = userId,
                    currentTokenHash = hashB,
                    now = now.plusSeconds(5),
                    absoluteExpiresAt = now.plusSeconds(3600),
                    idleExpiresAt = now.plusSeconds(600),
                    channel = AuthSessionChannel.WEB,
                ),
            )
        return legacyId to web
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
