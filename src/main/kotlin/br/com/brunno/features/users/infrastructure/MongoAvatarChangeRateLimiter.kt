package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarChangeRateLimitAdmissionService
import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimitQuota
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import com.mongodb.MongoException
import com.mongodb.WriteConcern
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Indexes
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Updates
import org.bson.Document
import java.time.Clock
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * MongoDB-backed fixed-window rate limiter for avatar mutations.
 * Uses a dedicated collection (`avatar_rate_limit_windows`) so avatar traffic
 * never shares counters or TTL state with login rate limiting.
 *
 * Origin quota is checked before per-user quota; if the per-user quota rejects,
 * the origin debit is intentionally not rolled back (consistent with the login
 * limiter, without requiring multi-document transactions on standalone MongoDB).
 * Any MongoDB error propagates to fail closed at the HTTP boundary without
 * touching S3 or profile state.
 */
class MongoAvatarChangeRateLimiter internal constructor(
    mongoClient: MongoClient,
    databaseName: String,
    private val settings: ProductionAvatarRateLimitSettings,
    private val clock: Clock = Clock.systemUTC(),
) : AvatarChangeRateLimiter {
    private val windows: MongoCollection<Document>
    private val ttlLock = Any()

    @Volatile
    private var ttlReady = false

    init {
        require(databaseName.isNotBlank()) { "MongoDB database name is required" }
        windows =
            mongoClient
                .getDatabase(databaseName)
                .getCollection(COLLECTION_NAME)
                .withWriteConcern(WriteConcern.JOURNALED)
    }

    override fun reserveAttempt(
        userId: UUID,
        clientIp: String,
    ): AvatarChangeRateLimitDecision {
        val ip = clientIp.trim()
        require(ip.isNotEmpty() && ip.length <= AvatarChangeRateLimitAdmissionService.MAX_CLIENT_IP_LENGTH) {
            "A verified client IP address is required"
        }

        ensureExpireAtIndex()
        val nowEpoch = clock.instant().epochSecond

        val originOutcome =
            consumeBucket(
                scope = AvatarRateLimitKeyHasher.SCOPE_ORIGIN,
                subject = ip,
                quota = settings.policy.perOrigin,
                nowEpoch = nowEpoch,
            )
        if (originOutcome is AvatarChangeRateLimitDecision.Rejected) return originOutcome

        return consumeBucket(
            scope = AvatarRateLimitKeyHasher.SCOPE_USER,
            subject = userId.toString(),
            quota = settings.policy.perUser,
            nowEpoch = nowEpoch,
        )
    }

    private fun consumeBucket(
        scope: String,
        subject: String,
        quota: AvatarChangeRateLimitQuota,
        nowEpoch: Long,
    ): AvatarChangeRateLimitDecision {
        val windowIndex = Math.floorDiv(nowEpoch, quota.windowSeconds)
        val retryAfter = quota.windowSeconds - Math.floorMod(nowEpoch, quota.windowSeconds)
        val windowStart = Math.multiplyExact(windowIndex, quota.windowSeconds)
        val windowEnd = Math.multiplyExact(Math.addExact(windowIndex, 1L), quota.windowSeconds)
        val bucketId = settings.selectHasher(windowStart).bucketKey(scope, subject, windowIndex)

        val updated = atomicIncrement(bucketId, windowEnd)
        val attempts =
            (updated[FIELD_ATTEMPTS] as? Number)?.toLong()
                ?: error("Avatar rate-limit counter is missing or invalid")
        check(attempts > 0) { "Avatar rate-limit counter must be positive" }

        return if (attempts <= quota.maxAttempts) {
            AvatarChangeRateLimitDecision.Allowed
        } else {
            AvatarChangeRateLimitDecision.Rejected(retryAfter)
        }
    }

    private fun atomicIncrement(
        bucketId: String,
        windowEndEpoch: Long,
    ): Document {
        val query = Filters.eq(FIELD_ID, bucketId)
        val mutation =
            Updates.combine(
                Updates.inc(FIELD_ATTEMPTS, 1L),
                Updates.setOnInsert(FIELD_EXPIRE_AT, Date.from(Instant.ofEpochSecond(windowEndEpoch))),
            )
        val opts = FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER)
        return try {
            windows.findOneAndUpdate(query, mutation, opts)
        } catch (err: MongoException) {
            if (err.code != DUPLICATE_KEY_CODE) throw err
            windows.findOneAndUpdate(query, mutation, opts)
        } ?: error("Avatar rate-limit counter update returned no document")
    }

    private fun ensureExpireAtIndex() {
        if (ttlReady) return
        synchronized(ttlLock) {
            if (ttlReady) return
            windows.createIndex(
                Indexes.ascending(FIELD_EXPIRE_AT),
                IndexOptions().expireAfter(0L, TimeUnit.SECONDS),
            )
            ttlReady = true
        }
    }

    companion object {
        const val COLLECTION_NAME: String = "avatar_rate_limit_windows"
        private const val FIELD_ID: String = "_id"
        private const val FIELD_ATTEMPTS: String = "attempts"
        private const val FIELD_EXPIRE_AT: String = "expireAt"
        private const val DUPLICATE_KEY_CODE: Int = 11000
    }
}
