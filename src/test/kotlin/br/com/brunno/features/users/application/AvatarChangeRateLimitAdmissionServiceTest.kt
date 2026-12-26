package br.com.brunno.features.users.application

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

class AvatarChangeRateLimitAdmissionServiceTest {
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000201")

    @Test
    fun `default policy uses 10 per user and 40 per origin in 900 seconds`() {
        val policy = AvatarChangeRateLimitPolicy()
        assertEquals(10, policy.perUser.maxAttempts)
        assertEquals(900L, policy.perUser.windowSeconds)
        assertEquals(40, policy.perOrigin.maxAttempts)
        assertEquals(900L, policy.perOrigin.windowSeconds)
    }

    @Test
    fun `quota rejects non-positive attempts or out-of-range windows`() {
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitQuota(0, 900) }
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitQuota(-1, 900) }
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitQuota(1, 0) }
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitQuota(1, 86_401) }
        assertEquals(1, AvatarChangeRateLimitQuota(1, 1).maxAttempts)
        assertEquals(86_400L, AvatarChangeRateLimitQuota(1, 86_400).windowSeconds)
    }

    @Test
    fun `rejected decision and exception require positive retry-after`() {
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitDecision.Rejected(0) }
        assertThrows(IllegalArgumentException::class.java) { AvatarChangeRateLimitDecision.Rejected(-5) }
        assertThrows(IllegalArgumentException::class.java) { AvatarRateLimitExceededException(0) }
        assertThrows(IllegalArgumentException::class.java) { AvatarRateLimitExceededException(-1) }
    }

    @Test
    fun `reserve allows admitted attempt and trims client IP`() {
        var seenUser: UUID? = null
        var seenIp: String? = null
        val service =
            AvatarChangeRateLimitAdmissionService(
                object : AvatarChangeRateLimiter {
                    override fun reserveAttempt(
                        userId: UUID,
                        clientIp: String,
                    ): AvatarChangeRateLimitDecision {
                        seenUser = userId
                        seenIp = clientIp
                        return AvatarChangeRateLimitDecision.Allowed
                    }
                },
            )

        service.reserve(userId, "  192.0.2.15  ")

        assertEquals(userId, seenUser)
        assertEquals("192.0.2.15", seenIp)
    }

    @Test
    fun `reserve throws AvatarRateLimitExceededException when rejected`() {
        val service =
            AvatarChangeRateLimitAdmissionService(
                object : AvatarChangeRateLimiter {
                    override fun reserveAttempt(
                        userId: UUID,
                        clientIp: String,
                    ): AvatarChangeRateLimitDecision = AvatarChangeRateLimitDecision.Rejected(123L)
                },
            )

        val failure =
            assertThrows(AvatarRateLimitExceededException::class.java) {
                service.reserve(userId, "192.0.2.15")
            }
        assertEquals(123L, failure.retryAfterSeconds)
    }

    @Test
    fun `reserve rejects blank or oversized client IP before calling limiter`() {
        var called = false
        val service =
            AvatarChangeRateLimitAdmissionService(
                object : AvatarChangeRateLimiter {
                    override fun reserveAttempt(
                        userId: UUID,
                        clientIp: String,
                    ): AvatarChangeRateLimitDecision {
                        called = true
                        return AvatarChangeRateLimitDecision.Allowed
                    }
                },
            )

        assertThrows(IllegalArgumentException::class.java) { service.reserve(userId, "   ") }
        assertThrows(IllegalArgumentException::class.java) { service.reserve(userId, "a".repeat(65)) }
        assertEquals(false, called)
    }

    @Test
    fun `reserve wraps limiter failure in AvatarRateLimitUnavailableException fail-closed`() {
        val rootCause = IllegalStateException("storage offline")
        val service =
            AvatarChangeRateLimitAdmissionService(
                object : AvatarChangeRateLimiter {
                    override fun reserveAttempt(
                        userId: UUID,
                        clientIp: String,
                    ): AvatarChangeRateLimitDecision = throw rootCause
                },
            )

        val failure =
            assertThrows(AvatarRateLimitUnavailableException::class.java) {
                service.reserve(userId, "192.0.2.15")
            }
        assertEquals(rootCause, failure.cause)
    }
}
