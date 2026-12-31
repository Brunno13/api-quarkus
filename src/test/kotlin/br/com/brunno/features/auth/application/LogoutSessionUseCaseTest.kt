package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class LogoutSessionUseCaseTest {
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000123")
    private val otherUserId = UUID.fromString("00000000-0000-0000-0000-000000000456")
    private val now = Instant.parse("2026-12-19T21:00:00Z")

    private fun useCase(sessions: AuthSessionRepository): LogoutSessionUseCase =
        LogoutSessionUseCase(
            sessions,
            TestClock(now.plusNanos(456_789)),
        )

    private fun seed(
        sessions: InMemorySessions,
        owner: UUID = userId,
        status: AuthSessionStatus = AuthSessionStatus.ACTIVE,
    ): AuthSession {
        val session =
            AuthSession(
                id = UUID.randomUUID(),
                userId = owner,
                status = status,
                currentTokenHash = "a".repeat(64),
                usedTokenHashes = emptySet(),
                createdAt = now,
                lastUsedAt = now,
                absoluteExpiresAt = now.plusSeconds(2_592_000L),
                idleExpiresAt = now.plusSeconds(604_800L),
                revokedAt = if (status == AuthSessionStatus.REVOKED) now else null,
            )
        sessions.seed(session)
        return session
    }

    @Test
    fun `logout revokes the active session of the owner`() {
        val sessions = InMemorySessions()
        val session = seed(sessions)

        useCase(sessions).execute(userId, session.id)

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
        assertEquals(now, sessions.findById(session.id)?.revokedAt)
    }

    @Test
    fun `logout is idempotent for an already revoked session`() {
        val sessions = InMemorySessions()
        val session = seed(sessions)
        useCase(sessions).execute(userId, session.id)

        // A client retrying after a lost response must not fail.
        useCase(sessions).execute(userId, session.id)

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
        assertEquals(now, sessions.findById(session.id)?.revokedAt)
    }

    @Test
    fun `logout of an unknown session does not reveal its existence`() {
        val sessions = InMemorySessions()
        seed(sessions)

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(userId, UUID.randomUUID())
        }
    }

    @Test
    fun `logout cannot revoke a session owned by another user`() {
        val sessions = InMemorySessions()
        val session = seed(sessions, owner = otherUserId)

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(userId, session.id)
        }

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(session.id)?.status)
        assertTrue(sessions.revokedIds.isEmpty())
    }

    private open class InMemorySessions : AuthSessionRepository {
        private val sessions = ConcurrentHashMap<UUID, AuthSession>()
        val revokedIds = mutableListOf<UUID>()

        fun seed(session: AuthSession) {
            sessions[session.id] = session
        }

        override fun create(session: AuthSession): AuthSession = seed(session).let { session }

        override fun findById(id: UUID): AuthSession? = sessions[id]

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> = throw AssertionError("Unexpected findActiveByUserId")

        override fun findByTokenHash(tokenHash: String): AuthSession? =
            sessions.values.firstOrNull {
                it.currentTokenHash == tokenHash || tokenHash in it.usedTokenHashes
            }

        override fun rotateCurrentTokenHash(
            sessionId: UUID,
            expectedCurrentHash: String,
            newTokenHash: String,
            now: Instant,
            idleExpiresAt: Instant,
            userAgent: String?,
            ipAddress: String?,
            expectedChannel: AuthSessionChannel?,
            maxRotations: Int,
        ): AuthSession? = throw AssertionError("Unexpected rotation")

        override fun revokeIfActive(
            sessionId: UUID,
            now: Instant,
        ): Boolean {
            var revokedNow = false
            sessions.computeIfPresent(sessionId) { _, current ->
                if (current.status != AuthSessionStatus.ACTIVE) {
                    return@computeIfPresent current
                }
                revokedNow = true
                current.revoked(now)
            }
            if (revokedNow) revokedIds += sessionId
            return revokedNow
        }

        override fun revokeActiveByUserId(
            userId: UUID,
            excludeSessionId: UUID?,
            now: Instant,
        ): Long = throw AssertionError("Unexpected bulk revocation")
    }

    private class TestClock(
        private val instant: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
