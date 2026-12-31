package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class LoginPersistedUserUseCaseTest {
    private val user =
        User(
            id = UUID.fromString("00000000-0000-0000-0000-000000000123"),
            name = "Example User",
            email = "person@example.com",
            roles = setOf(UserRole.USER, UserRole.ADMIN),
        )
    private val now = Instant.parse("2026-12-19T21:00:00Z")
    private val policy = SessionPolicy(2_592_000L, 604_800L)

    @Test
    fun `valid credentials open a session and issue a token bound to it`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val generator = FixedGenerator()
        val useCase = useCase(user, credential(), issuer, sessions, generator)

        val result = useCase.execute("  PERSON@EXAMPLE.COM  ", "correct-password")

        assertSame(user, result.user)
        assertSame(user, issuer.issuedFor)
        assertEquals(result.session.id, issuer.issuedSessionId)
        assertEquals(1, issuer.calls)
        assertEquals("signed-test-token", result.token.accessToken)
        assertEquals(900L, result.token.expiresInSeconds)
        assertEquals(user.id, result.user.id)
        assertEquals(setOf(UserRole.USER, UserRole.ADMIN), result.user.roles)

        assertEquals(1, sessions.created.size)
        val created = sessions.created.single()
        assertEquals(user.id, created.userId)
        assertEquals(generator.issued.tokenHash, created.currentTokenHash)
        assertEquals(AuthSessionStatus.ACTIVE, created.status)
        assertEquals(now, created.createdAt)
        assertEquals(now.plusSeconds(policy.absoluteTtlSeconds), created.absoluteExpiresAt)
        assertEquals(now.plusSeconds(policy.idleTtlSeconds), created.idleExpiresAt)
        assertSame(generator.issued, result.refreshToken)
    }

    @Test
    fun `wrong password never opens a session or issues a token`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val useCase = useCase(user, credential(), issuer, sessions, FixedGenerator())

        assertThrows(InvalidCredentialsException::class.java) {
            useCase.execute("person@example.com", "wrong-password")
        }

        assertEquals(0, issuer.calls)
        assertTrue(sessions.created.isEmpty())
    }

    @Test
    fun `unknown user never opens a session or issues a token`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val useCase = useCase(null, null, issuer, sessions, FixedGenerator())

        assertThrows(InvalidCredentialsException::class.java) {
            useCase.execute("missing@example.com", "correct-password")
        }

        assertEquals(0, issuer.calls)
        assertTrue(sessions.created.isEmpty())
    }

    @Test
    fun `user without credentials never opens a session or issues a token`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val useCase = useCase(user, null, issuer, sessions, FixedGenerator())

        assertThrows(InvalidCredentialsException::class.java) {
            useCase.execute("person@example.com", "correct-password")
        }

        assertEquals(0, issuer.calls)
        assertTrue(sessions.created.isEmpty())
    }

    @Test
    fun `malformed email never opens a session or issues a token`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val useCase = useCase(user, credential(), issuer, sessions, FixedGenerator())

        assertThrows(InvalidCredentialsException::class.java) {
            useCase.execute("not-an-email", "correct-password")
        }

        assertEquals(0, issuer.calls)
        assertTrue(sessions.created.isEmpty())
    }

    @Test
    fun `token issuer failure remains an operational error after the session is stored`() {
        val issuer = RecordingIssuer()
        val sessions = RecordingSessions()
        val failure = IllegalStateException("signing key unavailable")
        issuer.error = failure
        val useCase = useCase(user, credential(), issuer, sessions, FixedGenerator())

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                useCase.execute("person@example.com", "correct-password")
            }

        assertSame(failure, thrown)
        assertEquals(1, issuer.calls)
        assertEquals(1, sessions.created.size)
        // Best-effort compensation revokes the orphaned session immediately.
        assertEquals(listOf(sessions.created.single().id), sessions.revoked)
    }

    @Test
    fun `session store failure fails closed before token issuance`() {
        val issuer = RecordingIssuer()
        val sessions =
            RecordingSessions().apply {
                failure = IllegalStateException("session store unavailable")
            }
        val useCase = useCase(user, credential(), issuer, sessions, FixedGenerator())

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                useCase.execute("person@example.com", "correct-password")
            }

        assertEquals("session store unavailable", thrown.message)
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `issued token rejects blank value or nonpositive lifetime`() {
        assertThrows(IllegalArgumentException::class.java) {
            IssuedAccessToken("  ", 900L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IssuedAccessToken("signed-test-token", 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IssuedAccessToken("signed-test-token", -1L)
        }
    }

    @Test
    fun `application results do not expose bearer or refresh token material in strings`() {
        val token = IssuedAccessToken("private-signed-token", 900L)
        val refresh = IssuedRefreshToken("private-refresh-token", "a".repeat(64))
        val session =
            AuthSession.open(
                userId = user.id,
                currentTokenHash = refresh.tokenHash,
                now = now,
                absoluteExpiresAt = now.plusSeconds(policy.absoluteTtlSeconds),
                idleExpiresAt = now.plusSeconds(policy.idleTtlSeconds),
            )
        val result = AuthenticatedSession(user, token, session, refresh)

        assertFalse(token.toString().contains(token.accessToken))
        assertTrue(token.toString().contains("[REDACTED]"))
        assertFalse(refresh.toString().contains(refresh.token))
        assertFalse(refresh.toString().contains(refresh.tokenHash))
        assertFalse(result.toString().contains(token.accessToken))
        assertFalse(result.toString().contains(refresh.token))
        assertFalse(result.toString().contains(refresh.tokenHash))
        assertFalse(result.toString().contains(user.email))
        assertTrue(result.toString().contains("[REDACTED]"))
        assertNotEquals(refresh.token, session.currentTokenHash)
    }

    private fun credential(): UserCredential = UserCredential(user.id, "stored-bcrypt-hash")

    private fun useCase(
        persistedUser: User?,
        credential: UserCredential?,
        issuer: TokenIssuer,
        sessions: AuthSessionRepository,
        generator: RefreshTokenGenerator,
    ): LoginPersistedUserUseCase {
        val authenticate =
            AuthenticatePersistedUserUseCase(
                FakeUsers(persistedUser),
                FakeCredentials(credential),
                FakePasswords(),
            )
        return LoginPersistedUserUseCase(
            authenticate,
            issuer,
            sessions,
            generator,
            policy,
            Clock.fixed(now.plusNanos(456_789), ZoneOffset.UTC),
        )
    }

    private class FakeUsers(
        private val persistedUser: User?,
    ) : UserRepository {
        override fun findByEmail(email: String): User? = persistedUser?.takeIf { it.email == email }

        override fun findById(id: UUID): User? = throw AssertionError("Unexpected lookup by ID")

        override fun create(user: User): User = throw AssertionError("Unexpected user creation")
    }

    private class FakeCredentials(
        private val credential: UserCredential?,
    ) : UserCredentialRepository {
        override fun findByUserId(userId: UUID): UserCredential? = credential?.takeIf { it.userId == userId }

        override fun create(credential: UserCredential): UserCredential {
            val reason = "Unexpected credential creation"
            throw AssertionError(reason)
        }

        override fun updatePasswordHash(
            userId: UUID,
            newPasswordHash: String,
        ): Boolean = throw AssertionError("Unexpected credential update")
    }

    private class FakePasswords : PasswordHasher {
        override fun hash(rawPassword: String): String = "dummy-bcrypt-hash"

        override fun verify(
            rawPassword: String,
            encodedHash: String,
        ): Boolean = rawPassword == "correct-password" && encodedHash == "stored-bcrypt-hash"
    }

    private class RecordingSessions : AuthSessionRepository {
        val created = mutableListOf<AuthSession>()
        val revoked = mutableListOf<UUID>()
        var failure: RuntimeException? = null

        override fun create(session: AuthSession): AuthSession {
            failure?.let { throw it }
            created += session
            return session
        }

        override fun findById(id: UUID): AuthSession? = throw AssertionError("Unexpected findById")

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> = throw AssertionError("Unexpected findActiveByUserId")

        override fun findByTokenHash(tokenHash: String): AuthSession? = throw AssertionError("Unexpected findByHash")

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
            revoked += sessionId
            return true
        }

        override fun revokeActiveByUserId(
            userId: UUID,
            excludeSessionId: UUID?,
            now: Instant,
        ): Long = throw AssertionError("Unexpected bulk revocation")
    }

    private class FixedGenerator : RefreshTokenGenerator {
        val issued = IssuedRefreshToken("fixed-refresh-token", "b".repeat(64))

        override fun generate(): IssuedRefreshToken = issued

        override fun hash(rawToken: String): String = issued.tokenHash
    }

    private class RecordingIssuer : TokenIssuer {
        var calls: Int = 0
        var issuedFor: User? = null
        var issuedSessionId: UUID? = null
        var error: RuntimeException? = null

        override fun issue(
            user: User,
            sessionId: UUID,
        ): IssuedAccessToken {
            calls++
            issuedFor = user
            issuedSessionId = sessionId
            error?.let { throw it }
            return IssuedAccessToken("signed-test-token", 900L)
        }
    }
}
