package br.com.brunno.shared.http

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface RateLimitDecision {
    data object Allowed : RateLimitDecision

    data class Rejected(
        val retryAfterSeconds: Long,
        val saturated: Boolean = false,
    ) : RateLimitDecision
}

/**
 * Thread-safe, bounded-memory fixed-window HTTP rate limiter (AQK-29).
 *
 * - Keys are keyed with a random per-process HMAC-SHA256 secret so raw IPs and
 *   account IDs are never retained in map keys or emitted in logs.
 * - Expired buckets are evicted opportunistically and on capacity pressure.
 * - Under saturation (all `maxBuckets` active for a brand-new key), the limiter
 *   fails closed with [RateLimitDecision.Rejected] (`saturated = true`) instead
 *   of growing memory unboundedly or letting requests bypass protection.
 */
class InMemoryHttpRateLimiter internal constructor(
    private val maxBuckets: Int,
    private val clock: Clock,
    private val sweepInterval: Long = DEFAULT_SWEEP_INTERVAL,
) {
    private data class BucketState(
        val windowStartSecond: Long,
        val expiresAtSecond: Long,
        val count: Int,
    )

    private val hmacKey: SecretKeySpec =
        ByteArray(HMAC_KEY_BYTES)
            .also { SecureRandom().nextBytes(it) }
            .let { SecretKeySpec(it, HMAC_ALGORITHM) }

    private val threadLocalMac: ThreadLocal<Mac> =
        ThreadLocal.withInitial {
            Mac.getInstance(HMAC_ALGORITHM).apply { init(hmacKey) }
        }

    private val buckets = ConcurrentHashMap<String, BucketState>()
    private val operations = AtomicLong(0L)
    private val capacityLock = Any()

    init {
        require(maxBuckets >= 1) { "maxBuckets must be positive" }
        require(sweepInterval >= 1L) { "sweepInterval must be positive" }
    }

    fun tryAcquire(
        scope: String,
        subject: String,
        quota: HttpRateLimitQuota,
    ): RateLimitDecision {
        val nowSecond = clock.instant().epochSecond
        val key = hashKey(scope, subject)
        if (operations.incrementAndGet() % sweepInterval == 0L) {
            evictExpired(nowSecond)
        }
        return if (buckets.containsKey(key)) {
            advanceExistingOrNew(key, nowSecond, quota)
        } else {
            acquireNewKey(key, nowSecond, quota)
        }
    }

    private fun acquireNewKey(
        key: String,
        nowSecond: Long,
        quota: HttpRateLimitQuota,
    ): RateLimitDecision =
        synchronized(capacityLock) {
            if (!buckets.containsKey(key) && buckets.size >= maxBuckets) {
                evictExpired(nowSecond)
            }
            if (!buckets.containsKey(key) && buckets.size >= maxBuckets) {
                RateLimitDecision.Rejected(
                    retryAfterSeconds = quota.windowSeconds.toLong().coerceAtLeast(1L),
                    saturated = true,
                )
            } else {
                advanceExistingOrNew(key, nowSecond, quota)
            }
        }

    internal fun activeBucketCount(): Int = buckets.size

    internal fun reset() {
        buckets.clear()
        operations.set(0L)
    }

    private fun advanceExistingOrNew(
        key: String,
        nowSecond: Long,
        quota: HttpRateLimitQuota,
    ): RateLimitDecision {
        var decision: RateLimitDecision = RateLimitDecision.Allowed
        buckets.compute(key) { _, current ->
            val windowSeconds = quota.windowSeconds.toLong()
            val windowStart = nowSecond - Math.floorMod(nowSecond, windowSeconds)
            val expiresAt = windowStart + windowSeconds
            val active =
                current != null &&
                    current.expiresAtSecond > nowSecond &&
                    current.windowStartSecond == windowStart
            if (!active) {
                decision = RateLimitDecision.Allowed
                BucketState(windowStart, expiresAt, count = 1)
            } else if (current.count >= quota.maxRequests) {
                val retryAfter = (current.expiresAtSecond - nowSecond).coerceAtLeast(1L)
                decision = RateLimitDecision.Rejected(retryAfterSeconds = retryAfter)
                current
            } else {
                decision = RateLimitDecision.Allowed
                current.copy(count = current.count + 1)
            }
        }
        return decision
    }

    private fun evictExpired(nowSecond: Long) {
        buckets.entries.removeIf { (_, state) -> state.expiresAtSecond <= nowSecond }
    }

    private fun hashKey(
        scope: String,
        subject: String,
    ): String {
        val mac = threadLocalMac.get()
        mac.reset()
        mac.update(scope.toByteArray(StandardCharsets.UTF_8))
        mac.update(SEPARATOR_BYTE)
        val digest = mac.doFinal(subject.toByteArray(StandardCharsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private companion object {
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val HMAC_KEY_BYTES = 32
        const val SEPARATOR_BYTE: Byte = 0
        const val DEFAULT_SWEEP_INTERVAL = 256L
    }
}
