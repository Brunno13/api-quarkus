package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class GetSessionUseCaseTest {
    private val user =
        User(
            id = UUID.fromString("00000000-0000-0000-0000-000000000123"),
            name = "Example User",
            email = "person@example.com",
            roles = setOf(UserRole.USER),
        )
    private val now = Instant.parse("2026-12-19T21:00:00Z")

    private fun useCase(
        sessions: AuthSessionRepository,
        users: UserRepository = FixedUsers(user),
    ): GetSessionUseCase = GetSessionUseCase(sessions, users, TestClock(now))

    private fun seed(
        sessions: InMemorySessions,
        owner: UUID = user.id,
        status: AuthSessionStatus = AuthSessionStatus.ACTIVE,
        absoluteExpiresAt: Instant = now.plusSeconds(2_592_000L),
        idleExpiresAt: Instant = now.plusSeconds(604_800L),
        at: Instant = now,
    ): AuthSession {
        val session =
            AuthSession(
                id = UUID.randomUUID(),
                userId = owner,
                status = status,
                currentTokenHash = "a".repeat(64),
                usedTokenHashes = emptySet(),
                createdAt = at,
                lastUsedAt = at,
                absoluteExpiresAt = absoluteExpiresAt,
                idleExpiresAt = idleExpiresAt,
                revokedAt = if (status == AuthSessionStatus.REVOKED) now else null,
            )
        sessions.seed(session)
        return session
    }

    @Test
    fun `active session restores the identity of its owner`() {
        val sessions = InMemorySessions()
        val session = seed(sessions)

        val result = useCase(sessions).execute(user.id, session.id)

        assertEquals(user.id, result.user.id)
        assertEquals(session.id, result.session.id)
        assertEquals(session.absoluteExpiresAt, result.session.absoluteExpiresAt)
    }

    @Test
    fun `revoked session no longer restores identity`() {
        val sessions = InMemorySessions()
        val session = seed(sessions, status = AuthSessionStatus.REVOKED)

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(user.id, session.id)
        }
    }

    @Test
    fun `expired session no longer restores identity`() {
        val sessions = InMemorySessions()
        val idleExpired = seed(sessions, idleExpiresAt = now.minusSeconds(1))
        val absoluteExpired =
            seed(
                sessions,
                absoluteExpiresAt = now.minusSeconds(1),
                at = now.minusSeconds(100),
            )

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(user.id, idleExpired.id)
        }
        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(user.id, absoluteExpired.id)
        }
    }

    @Test
    fun `session of another user is never restored`() {
        val sessions = InMemorySessions()
        val other =
            User(
                id = UUID.fromString("00000000-0000-0000-0000-000000000456"),
                name = "Other User",
                email = "other@example.com",
            )
        val session = seed(sessions, owner = other.id)

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(user.id, session.id)
        }
    }

    @Test
    fun `deleted user no longer restores a stored session`() {
        val sessions = InMemorySessions()
        val session = seed(sessions)

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions, users = FixedUsers(null)).execute(user.id, session.id)
        }
    }

    @Test
    fun `unknown session is rejected`() {
        val sessions = InMemorySessions()

        assertThrows(SessionNotFoundException::class.java) {
            useCase(sessions).execute(user.id, UUID.randomUUID())
        }
    }

    private class FixedUsers(
        private val persisted: User?,
    ) : UserRepository {
        override fun findById(id: UUID): User? = persisted?.takeIf { it.id == id }

        override fun findByEmail(email: String): User? = null

        override fun create(user: User): User = throw AssertionError("Unexpected user creation")
    }

    private open class InMemorySessions : AuthSessionRepository {
        private val sessions = ConcurrentHashMap<UUID, AuthSession>()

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
        ): Boolean = throw AssertionError("Unexpected revocation")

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
