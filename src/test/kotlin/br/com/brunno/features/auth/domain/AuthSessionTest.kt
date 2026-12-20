package br.com.brunno.features.auth.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class AuthSessionTest {
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000123")
    private val now = Instant.parse("2026-12-19T21:00:00Z")
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)
    private val hashC = "c".repeat(64)

    private fun open(
        at: Instant = now,
        absoluteTtlSeconds: Long = 2_592_000L,
        idleTtlSeconds: Long = 604_800L,
    ): AuthSession =
        AuthSession.open(
            userId = userId,
            currentTokenHash = hashA,
            now = at,
            absoluteExpiresAt = at.plusSeconds(absoluteTtlSeconds),
            idleExpiresAt = at.plusSeconds(idleTtlSeconds),
        )

    @Test
    fun `open creates an active session with the given deadlines`() {
        val session = open()

        assertEquals(userId, session.userId)
        assertEquals(AuthSessionStatus.ACTIVE, session.status)
        assertEquals(hashA, session.currentTokenHash)
        assertTrue(session.usedTokenHashes.isEmpty())
        assertEquals(now, session.createdAt)
        assertEquals(now, session.lastUsedAt)
        assertEquals(now.plusSeconds(2_592_000L), session.absoluteExpiresAt)
        assertEquals(now.plusSeconds(604_800L), session.idleExpiresAt)
        assertEquals(null, session.revokedAt)
        assertTrue(session.isActiveAt(now))
    }

    @Test
    fun `session is inactive at the idle or absolute deadline`() {
        val session = open(absoluteTtlSeconds = 1_000L, idleTtlSeconds = 500L)

        assertTrue(session.isActiveAt(now.plusSeconds(499)))
        assertFalse(session.isActiveAt(now.plusSeconds(500)), "idle deadline is exclusive")
        assertFalse(session.isActiveAt(now.plusSeconds(999)), "the earlier idle deadline dominates")
        assertFalse(session.isActiveAt(now.plusSeconds(1_000)), "absolute deadline is exclusive")
    }

    @Test
    fun `rotation consumes the previous hash and slides the idle deadline only`() {
        val session = open()
        val later = now.plusSeconds(100)

        val rotated = session.rotated(hashB, later, later.plusSeconds(604_800L))

        assertNotSame(session, rotated)
        assertEquals(session.id, rotated.id)
        assertEquals(session.userId, rotated.userId)
        assertEquals(hashB, rotated.currentTokenHash)
        assertEquals(setOf(hashA), rotated.usedTokenHashes)
        assertEquals(now, rotated.createdAt)
        assertEquals(later, rotated.lastUsedAt)
        assertEquals(session.absoluteExpiresAt, rotated.absoluteExpiresAt)
        assertEquals(later.plusSeconds(604_800L), rotated.idleExpiresAt)
        assertEquals(AuthSessionStatus.ACTIVE, rotated.status)
        // The original instance is unchanged.
        assertEquals(hashA, session.currentTokenHash)
        assertTrue(session.usedTokenHashes.isEmpty())
    }

    @Test
    fun `rotation rejects expired state and zero length idle windows`() {
        val session = open().rotated(hashB, now.plusSeconds(1), now.plusSeconds(2))
        val expiry = now.plusSeconds(2)
        assertThrows(IllegalArgumentException::class.java) { session.rotated(hashC, expiry, expiry.plusSeconds(1)) }
        assertThrows(IllegalArgumentException::class.java) { open().rotated(hashB, now, now.plusNanos(1)) }
        assertThrows(IllegalArgumentException::class.java) { session.rotated(hashA, now.plusSeconds(1), expiry) }
        assertEquals(now.plusMillis(123), open().revoked(now.plusNanos(123_456_789)).revokedAt)
    }

    @Test
    fun `rotation accumulates used hashes across a chain`() {
        val session = open().rotated(hashB, now.plusSeconds(1), now.plusSeconds(3))
        val chained = session.rotated(hashC, now.plusSeconds(2), now.plusSeconds(3))

        assertEquals(setOf(hashA, hashB), chained.usedTokenHashes)
        assertEquals(hashC, chained.currentTokenHash)
    }

    @Test
    fun `revocation marks the session and is idempotent`() {
        val session = open()

        val revoked = session.revoked(now.plusSeconds(10))

        assertEquals(AuthSessionStatus.REVOKED, revoked.status)
        assertEquals(now.plusSeconds(10), revoked.revokedAt)
        assertFalse(revoked.isActiveAt(now.plusSeconds(10)))

        val again = revoked.revoked(now.plusSeconds(20))
        assertSame(revoked, again)
        assertEquals(now.plusSeconds(10), again.revokedAt)
    }

    @Test
    fun `revoked session keeps its token state for audit`() {
        val session = open().rotated(hashB, now.plusSeconds(1), now.plusSeconds(2))
        val revoked = session.revoked(now.plusSeconds(3))

        assertEquals(hashB, revoked.currentTokenHash)
        assertEquals(setOf(hashA), revoked.usedTokenHashes)
    }

    @Test
    fun `invalid state transitions are rejected`() {
        val session = open()

        assertThrows(IllegalArgumentException::class.java) { session.rotated(hashA, now, now) }
        assertThrows(IllegalArgumentException::class.java) { session.rotated("not-a-hash", now, now) }
        assertThrows(IllegalArgumentException::class.java) {
            session.rotated(hashB, now.minusSeconds(1), now)
        }
        assertThrows(IllegalArgumentException::class.java) { session.revoked(now.minusSeconds(1)) }
        assertThrows(IllegalArgumentException::class.java) {
            AuthSession.open(userId, "A".repeat(64), now, now.plusSeconds(10), now.plusSeconds(5))
        }
    }

    @Test
    fun `session string never renders token material`() {
        val rendered = open().toString()

        assertFalse(rendered.contains(hashA))
        assertTrue(rendered.contains("AuthSession"))
    }
}
