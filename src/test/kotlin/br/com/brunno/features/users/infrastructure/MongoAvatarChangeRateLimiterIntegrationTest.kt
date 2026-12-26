package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.auth.application.LoginAttemptDecision
import br.com.brunno.features.auth.application.LoginRateLimitPolicy
import br.com.brunno.features.auth.application.LoginRateLimitQuota
import br.com.brunno.features.auth.infrastructure.MongoLoginAttemptRateLimiter
import br.com.brunno.features.auth.infrastructure.ProductionLoginRateLimitSettings
import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimitPolicy
import br.com.brunno.features.users.application.AvatarChangeRateLimitQuota
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import com.mongodb.client.MongoDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Real-MongoDB integration tests for AQK-22 avatar change rate limiting.
 * Runs only under mongoIntegrationTest with disposable api_quarkus_it_* databases.
 */
@Tag("mongodb-integration")
class MongoAvatarChangeRateLimiterIntegrationTest {
    private val secret = ByteArray(32) { (it + 5).toByte() }
    private val nextSecret = ByteArray(32) { (it + 19).toByte() }
    private val encoded = Base64.getEncoder().encodeToString(secret)
    private val nextEncoded = Base64.getEncoder().encodeToString(nextSecret)

    private val now = Instant.now().plusSeconds(86_400).truncatedTo(ChronoUnit.HOURS)
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun `user quota allows exact budget and pseudonymizes stored keys`() =
        withIsolatedDatabase { client, db, name ->
            val userId = UUID.fromString("00000000-0000-0000-0000-000000000301")
            val ip = "192.0.2.55"
            val limiter = limiter(client, name, userMax = 2, originMax = 10, windowSeconds = 900)

            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(userId, ip))
            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(userId, ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(900), limiter.reserveAttempt(userId, ip))

            val docs = db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME).find().toList()
            assertEquals(2, docs.size)
            assertTrue(docs.any { it.getString("_id").startsWith("avatar-v1:user:") })
            assertTrue(docs.any { it.getString("_id").startsWith("avatar-v1:origin:") })
            assertTrue(
                docs.none { doc ->
                    val id = doc.getString("_id")
                    id.contains(userId.toString()) || id.contains(ip)
                },
            )
        }

    @Test
    fun `origin quota aggregates mutations across different accounts`() =
        withIsolatedDatabase { client, db, name ->
            val limiter = limiter(client, name, userMax = 10, originMax = 2, windowSeconds = 900)
            val ip = "192.0.2.60"

            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(UUID.randomUUID(), ip))
            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(UUID.randomUUID(), ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(900), limiter.reserveAttempt(UUID.randomUUID(), ip))

            val docs = db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME).find().toList()
            assertEquals(3, docs.size)
            assertEquals(1, docs.count { (it["attempts"] as Number).toLong() == 3L })
        }

    @Test
    fun `accounts remain isolated when origin budget is available`() =
        withIsolatedDatabase { client, _, name ->
            val limiter = limiter(client, name, userMax = 1, originMax = 10, windowSeconds = 900)
            val firstUser = UUID.randomUUID()
            val secondUser = UUID.randomUUID()
            val ip = "192.0.2.61"

            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(firstUser, ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(900), limiter.reserveAttempt(firstUser, ip))
            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(secondUser, ip))
        }

    @Test
    fun `window expiration opens fresh counters with exact expireAt and TTL index`() =
        withIsolatedDatabase { client, db, name ->
            val userId = UUID.randomUUID()
            val ip = "192.0.2.62"
            val firstWindow = limiter(client, name, userMax = 1, originMax = 1, windowSeconds = 60)

            assertEquals(AvatarChangeRateLimitDecision.Allowed, firstWindow.reserveAttempt(userId, ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(60), firstWindow.reserveAttempt(userId, ip))

            val secondWindow =
                limiter(
                    client = client,
                    name = name,
                    userMax = 1,
                    originMax = 1,
                    windowSeconds = 60,
                    clock = Clock.fixed(now.plusSeconds(61), ZoneOffset.UTC),
                )
            assertEquals(AvatarChangeRateLimitDecision.Allowed, secondWindow.reserveAttempt(userId, ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(59), secondWindow.reserveAttempt(userId, ip))

            val collection = db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME)
            val docs = collection.find().toList()
            assertEquals(4, docs.size)
            assertEquals(2, docs.count { it.getDate("expireAt") == Date.from(now.plusSeconds(60)) })
            assertEquals(2, docs.count { it.getDate("expireAt") == Date.from(now.plusSeconds(120)) })
            assertTrue(
                collection.listIndexes().any { index ->
                    index.get("key", org.bson.Document::class.java)?.getInteger("expireAt") == 1 &&
                        (index["expireAfterSeconds"] as? Number)?.toLong() == 0L
                },
            )
        }

    @Test
    fun `separate instances share persisted quota across replicas and restarts`() =
        withIsolatedDatabase { client, _, name ->
            val userId = UUID.randomUUID()
            val replicaA = limiter(client, name, userMax = 2, originMax = 10, windowSeconds = 900)
            val replicaB = limiter(client, name, userMax = 2, originMax = 10, windowSeconds = 900)

            assertEquals(AvatarChangeRateLimitDecision.Allowed, replicaA.reserveAttempt(userId, "192.0.2.70"))
            assertEquals(AvatarChangeRateLimitDecision.Allowed, replicaB.reserveAttempt(userId, "192.0.2.71"))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(900), replicaA.reserveAttempt(userId, "192.0.2.72"))
        }

    @Test
    fun `concurrent mutations enforce exact budget without overshooting`() =
        withIsolatedDatabase { client, db, name ->
            val userId = UUID.randomUUID()
            val ip = "192.0.2.80"
            val threads = 16
            val budget = 5
            val limiter = limiter(client, name, userMax = budget, originMax = 100, windowSeconds = 900)
            val ready = CountDownLatch(threads)
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val tasks =
                    List(threads) {
                        pool.submit(
                            Callable {
                                ready.countDown()
                                assertTrue(start.await(5, TimeUnit.SECONDS))
                                limiter.reserveAttempt(userId, ip)
                            },
                        )
                    }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                val results = tasks.map { it.get(15, TimeUnit.SECONDS) }
                assertEquals(budget, results.count { it == AvatarChangeRateLimitDecision.Allowed })
                assertEquals(threads - budget, results.count { it is AvatarChangeRateLimitDecision.Rejected })
            } finally {
                pool.shutdownNow()
            }

            val docs = db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME).find().toList()
            assertEquals(2, docs.size)
            assertTrue(docs.all { (it["attempts"] as Number).toLong() == threads.toLong() })
        }

    @Test
    fun `planned HMAC rotation preserves open windows and retires old key on switch`() =
        withIsolatedDatabase { client, _, name ->
            val policy =
                AvatarChangeRateLimitPolicy(
                    perUser = AvatarChangeRateLimitQuota(1, 300),
                    perOrigin = AvatarChangeRateLimitQuota(1, 60),
                )
            val switchAt = now.plusSeconds(30).toString()
            val initial = ProductionAvatarRateLimitSettings.parse(policy = policy, fallbackSecret = encoded)
            val staged =
                ProductionAvatarRateLimitSettings.parse(
                    policy = policy,
                    fallbackSecret = encoded,
                    fallbackNextSecret = nextEncoded,
                    fallbackSwitchAt = switchAt,
                )
            val retired = ProductionAvatarRateLimitSettings.parse(policy = policy, fallbackSecret = nextEncoded)
            val userId = UUID.randomUUID()
            val ip = "192.0.2.85"

            fun attempt(
                offsetSeconds: Long,
                settings: ProductionAvatarRateLimitSettings,
            ): AvatarChangeRateLimitDecision =
                MongoAvatarChangeRateLimiter(
                    client,
                    name,
                    settings,
                    Clock.fixed(now.plusSeconds(offsetSeconds), ZoneOffset.UTC),
                ).reserveAttempt(userId, ip)

            assertEquals(AvatarChangeRateLimitDecision.Allowed, attempt(20, initial))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(20), attempt(40, staged))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(240), attempt(60, staged))
            assertEquals(AvatarChangeRateLimitDecision.Allowed, attempt(300, staged))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(59), attempt(301, retired))
        }

    @Test
    fun `closed MongoDB client fails closed by propagating exception`() {
        val dbName = isolatedDatabaseName()
        val client = MongoClients.create(mongoUri())
        val limiter = limiter(client, dbName, userMax = 5, originMax = 20, windowSeconds = 900)
        client.close()

        assertThrows(RuntimeException::class.java) {
            limiter.reserveAttempt(UUID.randomUUID(), "192.0.2.90")
        }
    }

    @Test
    fun `avatar rate limiting does not interfere with login rate limiting`() =
        withIsolatedDatabase { client, db, name ->
            val ip = "192.0.2.99"
            val avatarLimiter = limiter(client, name, userMax = 1, originMax = 1, windowSeconds = 900)
            val loginSettings =
                ProductionLoginRateLimitSettings.parse(
                    encodedSecret = encoded,
                    policy = LoginRateLimitPolicy(LoginRateLimitQuota(1, 300), LoginRateLimitQuota(1, 60)),
                )
            val loginLimiter = MongoLoginAttemptRateLimiter(client, name, loginSettings, clock)

            val userId = UUID.randomUUID()
            assertEquals(AvatarChangeRateLimitDecision.Allowed, avatarLimiter.reserveAttempt(userId, ip))
            assertEquals(AvatarChangeRateLimitDecision.Rejected(900), avatarLimiter.reserveAttempt(userId, ip))

            assertEquals(LoginAttemptDecision.Allowed, loginLimiter.reserveAttempt("user@example.test", ip))
            assertEquals(LoginAttemptDecision.Rejected(60), loginLimiter.reserveAttempt("user@example.test", ip))

            assertEquals(2L, db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME).countDocuments())
            assertEquals(2L, db.getCollection(MongoLoginAttemptRateLimiter.COLLECTION_NAME).countDocuments())
            assertFalse(
                MongoAvatarChangeRateLimiter.COLLECTION_NAME == MongoLoginAttemptRateLimiter.COLLECTION_NAME,
            )
        }

    @Test
    fun `corrupted counter document fails closed`() =
        withIsolatedDatabase { client, db, name ->
            val userId = UUID.randomUUID()
            val ip = "192.0.2.105"
            val limiter = limiter(client, name, userMax = 5, originMax = 10, windowSeconds = 900)
            assertEquals(AvatarChangeRateLimitDecision.Allowed, limiter.reserveAttempt(userId, ip))

            val collection = db.getCollection(MongoAvatarChangeRateLimiter.COLLECTION_NAME)
            val doc = collection.find().first()!!
            collection.updateOne(
                com.mongodb.client.model.Filters
                    .eq("_id", doc.getString("_id")),
                com.mongodb.client.model.Updates
                    .set("attempts", "corrupted"),
            )

            assertThrows(RuntimeException::class.java) {
                limiter.reserveAttempt(userId, ip)
            }
        }

    private fun limiter(
        client: MongoClient,
        name: String,
        userMax: Int,
        originMax: Int,
        windowSeconds: Long,
        clock: Clock = this.clock,
    ): MongoAvatarChangeRateLimiter {
        val policy =
            AvatarChangeRateLimitPolicy(
                perUser = AvatarChangeRateLimitQuota(userMax, windowSeconds),
                perOrigin = AvatarChangeRateLimitQuota(originMax, windowSeconds),
            )
        val settings = ProductionAvatarRateLimitSettings.parse(policy = policy, fallbackSecret = encoded)
        return MongoAvatarChangeRateLimiter(client, name, settings, clock)
    }

    private fun withIsolatedDatabase(block: (MongoClient, MongoDatabase, String) -> Unit) {
        val dbName = isolatedDatabaseName()
        MongoClients.create(mongoUri()).use { client ->
            val database = client.getDatabase(dbName)
            try {
                block(client, database, dbName)
            } finally {
                database.drop()
            }
        }
    }

    private fun mongoUri(): String =
        System.getenv("MONGODB_URI")?.trim()?.takeIf { it.isNotEmpty() }
            ?: error("MONGODB_URI is required for MongoDB integration tests")

    private fun isolatedDatabaseName(): String {
        val configured =
            System.getenv("MONGODB_DATABASE")?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("MONGODB_DATABASE is required for MongoDB integration tests")
        require(configured.startsWith("api_quarkus_it_")) {
            "MONGODB_DATABASE must start with api_quarkus_it_"
        }
        return "${configured}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
    }
}
