package br.com.brunno.shared.http

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class InMemoryHttpRateLimiterTest {
    private class MutableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

    @Test
    fun `enforces fixed window quota, retry-after and resets on next window`() {
        val clock = MutableClock(Instant.parse("2026-12-27T12:00:10Z"))
        val limiter = InMemoryHttpRateLimiter(maxBuckets = 100, clock = clock)
        val quota = HttpRateLimitQuota(maxRequests = 3, windowSeconds = 60)

        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))

        val rejected = limiter.tryAcquire("read:ip", "192.0.2.1", quota) as RateLimitDecision.Rejected
        assertEquals(50L, rejected.retryAfterSeconds)
        assertEquals(false, rejected.saturated)

        // Distinct scope or subject is isolated.
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("write:ip", "192.0.2.1", quota))
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.2", quota))

        // Advance to next window.
        clock.now = Instant.parse("2026-12-27T12:01:00Z")
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))
    }

    @Test
    fun `fails closed under active bucket saturation and evicts expired buckets`() {
        val clock = MutableClock(Instant.parse("2026-12-27T12:00:00Z"))
        val limiter = InMemoryHttpRateLimiter(maxBuckets = 2, clock = clock, sweepInterval = 1000L)
        val quota = HttpRateLimitQuota(maxRequests = 5, windowSeconds = 60)

        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.2", quota))
        assertEquals(2, limiter.activeBucketCount())

        // Brand-new key while buckets are active must fail closed.
        val saturated = limiter.tryAcquire("read:ip", "192.0.2.3", quota) as RateLimitDecision.Rejected
        assertTrue(saturated.saturated)
        assertEquals(60L, saturated.retryAfterSeconds)
        assertEquals(2, limiter.activeBucketCount())

        // Existing active key continues to be tracked normally.
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.1", quota))

        // Once previous buckets expire, new key succeeds after automatic eviction.
        clock.now = Instant.parse("2026-12-27T12:01:00Z")
        assertEquals(RateLimitDecision.Allowed, limiter.tryAcquire("read:ip", "192.0.2.3", quota))
        assertEquals(1, limiter.activeBucketCount())
    }

    @Test
    fun `handles concurrent admissions atomically without exceeding quota`() {
        val clock = MutableClock(Instant.parse("2026-12-27T12:00:00Z"))
        val limiter = InMemoryHttpRateLimiter(maxBuckets = 100, clock = clock)
        val quota = HttpRateLimitQuota(maxRequests = 10, windowSeconds = 60)
        val threads = 20
        val start = CountDownLatch(threads)
        val allowed = AtomicInteger(0)
        val rejected = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures =
                List(threads) {
                    pool.submit {
                        start.countDown()
                        start.await()
                        when (limiter.tryAcquire("read:user", "user-1", quota)) {
                            RateLimitDecision.Allowed -> allowed.incrementAndGet()
                            is RateLimitDecision.Rejected -> rejected.incrementAndGet()
                        }
                    }
                }
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(10, allowed.get())
        assertEquals(10, rejected.get())
    }

    @Test
    fun `rejects invalid quotas and bucket bounds`() {
        assertThrows(IllegalArgumentException::class.java) { HttpRateLimitQuota(0, 60) }
        assertThrows(IllegalArgumentException::class.java) { HttpRateLimitQuota(10, 0) }
        assertThrows(IllegalArgumentException::class.java) { HttpRateLimitQuota(10, 86_401) }
        assertThrows(IllegalArgumentException::class.java) {
            GlobalHttpRateLimitSettings(
                enabled = true,
                readPerUser = HttpRateLimitQuota(120, 60),
                readPerIp = HttpRateLimitQuota(300, 60),
                writePerUser = HttpRateLimitQuota(40, 60),
                writePerIp = HttpRateLimitQuota(100, 60),
                maxBuckets = 50,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlobalHttpRateLimitRuntime(
                enabled = true,
                readUserMax = 0,
                readUserWindow = 60,
                readIpMax = 300,
                readIpWindow = 60,
                writeUserMax = 40,
                writeUserWindow = 60,
                writeIpMax = 100,
                writeIpWindow = 60,
                maxBuckets = 1000,
            )
        }
    }

    @Test
    fun `canonicalizes IPv4, IPv6 and IPv4-mapped IPv6 addresses consistently`() {
        assertEquals("192.0.2.1", HttpRateLimitFilterSupport.canonicalizeIp(" 192.0.2.1 "))
        assertEquals("192.0.2.1", HttpRateLimitFilterSupport.canonicalizeIp("::ffff:192.0.2.1"))
        assertEquals(
            HttpRateLimitFilterSupport.canonicalizeIp("2001:db8::1"),
            HttpRateLimitFilterSupport.canonicalizeIp("2001:0DB8:0000:0000:0000:0000:0000:0001"),
        )
        assertEquals("0:0:0:0:0:0:0:1", HttpRateLimitFilterSupport.canonicalizeIp("::1%lo0"))
        assertEquals(null, HttpRateLimitFilterSupport.canonicalizeIp("   "))
        assertEquals(null, HttpRateLimitFilterSupport.canonicalizeIp("1".repeat(129)))
    }
}
