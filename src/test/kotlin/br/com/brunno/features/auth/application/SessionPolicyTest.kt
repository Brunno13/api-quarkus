package br.com.brunno.features.auth.application

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SessionPolicyTest {
    @Test
    fun `default lifetimes match the documented production values`() {
        assertEquals(2_592_000L, SessionPolicy.DEFAULT_ABSOLUTE_TTL_SECONDS)
        assertEquals(604_800L, SessionPolicy.DEFAULT_IDLE_TTL_SECONDS)

        val policy = SessionPolicy(SessionPolicy.DEFAULT_ABSOLUTE_TTL_SECONDS, SessionPolicy.DEFAULT_IDLE_TTL_SECONDS)
        assertEquals(30L * 24 * 3600, policy.absoluteTtlSeconds)
        assertEquals(7L * 24 * 3600, policy.idleTtlSeconds)
    }

    @Test
    fun `idle lifetime must not exceed the absolute lifetime`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy(absoluteTtlSeconds = 3600L, idleTtlSeconds = 7200L)
        }
    }

    @Test
    fun `lifetimes below the minimum are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy(absoluteTtlSeconds = 59L, idleTtlSeconds = 59L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy(absoluteTtlSeconds = SessionPolicy.MAX_ABSOLUTE_TTL_SECONDS, idleTtlSeconds = 0L)
        }
    }

    @Test
    fun `lifetimes above the documented maximum are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy(absoluteTtlSeconds = SessionPolicy.MAX_ABSOLUTE_TTL_SECONDS + 1, idleTtlSeconds = 60L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionPolicy(
                absoluteTtlSeconds = SessionPolicy.MAX_ABSOLUTE_TTL_SECONDS,
                idleTtlSeconds = SessionPolicy.MAX_IDLE_TTL_SECONDS + 1,
            )
        }
    }

    @Test
    fun `equal absolute and idle lifetimes are allowed`() {
        val policy = SessionPolicy(3600L, 3600L)
        assertEquals(3600L, policy.absoluteTtlSeconds)
        assertEquals(3600L, policy.idleTtlSeconds)
    }
}
