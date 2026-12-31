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
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ChangePasswordUseCaseTest {
    private val now = Instant.parse("2026-12-23T18:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val user = User(UUID.randomUUID(), "Alice", "alice@example.org", setOf(UserRole.USER))
    private val currentPw = "old-strong-password-123"
    private val newPw = "new-strong-password-456"

    private fun setup(limiterDecision: LoginAttemptDecision = LoginAttemptDecision.Allowed): Fixture {
        val sessions = FakeSessions()
        val currentSession = openSession(user.id, "a".repeat(64))
        val otherSession = openSession(user.id, "b".repeat(64))
        sessions.create(currentSession)
        sessions.create(otherSession)
        val users = FakeUsers(user)
        val creds = FakeCredentials(UserCredential(user.id, "hash:$currentPw"))
        val hasher = FakeHasher()
        val limiter = FakeLimiter(limiterDecision)
        val useCase =
            ChangePasswordUseCase(
                sessions = sessions,
                users = users,
                credentials = creds,
                passwordHasher = hasher,
                admissionService = LoginRateLimitAdmissionService(limiter),
                clock = clock,
            )
        return Fixture(useCase, sessions, creds, hasher, limiter, currentSession, otherSession)
    }

    private fun openSession(
        owner: UUID,
        hash: String,
    ): AuthSession = AuthSession.open(owner, hash, now.minusSeconds(60), now.plusSeconds(3600), now.plusSeconds(1800))

    @Test
    fun `updates password hash and revokes all other active sessions`() {
        val f = setup()
        f.useCase.execute(user.id, f.current.id, currentPw, newPw, "192.0.2.10")

        assertEquals(1, f.limiter.calls)
        assertEquals(1, f.hasher.verifyCalls)
        assertEquals("hash:$newPw", f.creds.findByUserId(user.id)?.passwordHash)
        assertEquals(AuthSessionStatus.ACTIVE, f.sessions.findById(f.current.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, f.sessions.findById(f.other.id)?.status)
    }

    @Test
    fun `rate limit rejection prevents bcrypt verification and mutation`() {
        val f = setup(LoginAttemptDecision.Rejected(42))
        val error =
            assertThrows(LoginRateLimitExceededException::class.java) {
                f.useCase.execute(user.id, f.current.id, currentPw, newPw, "192.0.2.10")
            }
        assertEquals(42, error.retryAfterSeconds)
        assertEquals(0, f.hasher.verifyCalls)
        assertEquals("hash:$currentPw", f.creds.findByUserId(user.id)?.passwordHash)
        assertEquals(AuthSessionStatus.ACTIVE, f.sessions.findById(f.other.id)?.status)
    }

    @Test
    fun `wrong current password throws invalid credentials without updating hash`() {
        val f = setup()
        assertThrows(InvalidCredentialsException::class.java) {
            f.useCase.execute(user.id, f.current.id, "wrong-password-12345", newPw, "192.0.2.10")
        }
        assertEquals("hash:$currentPw", f.creds.findByUserId(user.id)?.passwordHash)
        assertEquals(AuthSessionStatus.ACTIVE, f.sessions.findById(f.other.id)?.status)
    }

    @Test
    fun `same or weak new password throws invalid initial password without consuming rate limit`() {
        val f = setup()
        for (bad in listOf(currentPw, "short", "x".repeat(73))) {
            assertThrows(InvalidInitialPasswordException::class.java) {
                f.useCase.execute(user.id, f.current.id, currentPw, bad, "192.0.2.10")
            }
        }
        assertEquals(0, f.limiter.calls)
        assertEquals(0, f.hasher.verifyCalls)
        assertEquals("hash:$currentPw", f.creds.findByUserId(user.id)?.passwordHash)
        assertTrue(f.sessions.findById(f.other.id)?.status == AuthSessionStatus.ACTIVE)
    }

    @Test
    fun `revoked current session is rejected before rate limit`() {
        val f = setup()
        f.sessions.revokeIfActive(f.current.id, now)
        assertThrows(SessionNotFoundException::class.java) {
            f.useCase.execute(user.id, f.current.id, currentPw, newPw, "192.0.2.10")
        }
        assertEquals(0, f.limiter.calls)
    }

    private data class Fixture(
        val useCase: ChangePasswordUseCase,
        val sessions: FakeSessions,
        val creds: FakeCredentials,
        val hasher: FakeHasher,
        val limiter: FakeLimiter,
        val current: AuthSession,
        val other: AuthSession,
    )

    private class FakeUsers(
        private val user: User,
    ) : UserRepository {
        override fun findById(id: UUID): User? = user.takeIf { it.id == id }

        override fun findByEmail(email: String): User? = user.takeIf { it.email == email }

        override fun create(user: User): User = user
    }

    private class FakeCredentials(
        private var credential: UserCredential?,
    ) : UserCredentialRepository {
        override fun findByUserId(userId: UUID): UserCredential? = credential?.takeIf { it.userId == userId }

        override fun create(credential: UserCredential): UserCredential = credential.also { this.credential = it }

        override fun updatePasswordHash(
            userId: UUID,
            newPasswordHash: String,
        ): Boolean {
            if (credential?.userId != userId) return false
            credential = UserCredential(userId, newPasswordHash)
            return true
        }
    }

    private class FakeHasher : PasswordHasher {
        var verifyCalls = 0

        override fun hash(rawPassword: String): String {
            require(rawPassword.toByteArray(Charsets.UTF_8).size <= 72)
            return "hash:$rawPassword"
        }

        override fun verify(
            rawPassword: String,
            encodedHash: String,
        ): Boolean {
            verifyCalls++
            return encodedHash == "hash:$rawPassword"
        }
    }

    private class FakeLimiter(
        private val decision: LoginAttemptDecision,
    ) : LoginAttemptRateLimiter {
        var calls = 0

        override fun reserveAttempt(
            normalizedEmail: String,
            clientIp: String,
        ): LoginAttemptDecision {
            calls++
            return decision
        }
    }

    private class FakeSessions : AuthSessionRepository {
        private val store = ConcurrentHashMap<UUID, AuthSession>()

        override fun create(session: AuthSession): AuthSession = session.also { store[it.id] = it }

        override fun findById(id: UUID): AuthSession? = store[id]

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> = store.values.filter { it.userId == userId && it.isActiveAt(now) }

        override fun findByTokenHash(tokenHash: String): AuthSession? = null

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
        ): AuthSession? = null

        override fun revokeIfActive(
            sessionId: UUID,
            now: Instant,
        ): Boolean {
            var changed = false
            store.computeIfPresent(sessionId) { _, s ->
                if (s.status == AuthSessionStatus.ACTIVE) {
                    changed = true
                    s.revoked(now)
                } else {
                    s
                }
            }
            return changed
        }

        override fun revokeActiveByUserId(
            userId: UUID,
            excludeSessionId: UUID?,
            now: Instant,
        ): Long {
            var count = 0L
            store.keys.toList().forEach { id ->
                if (excludeSessionId != null && id == excludeSessionId) return@forEach
                val s = store[id] ?: return@forEach
                if (s.userId == userId && revokeIfActive(id, now)) count++
            }
            return count
        }
    }
}
