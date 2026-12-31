package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class RefreshSessionUseCaseTest {
    private val user =
        User(
            id = UUID.fromString("00000000-0000-0000-0000-000000000123"),
            name = "Example User",
            email = "person@example.com",
            roles = setOf(UserRole.USER),
        )
    private val now = Instant.parse("2026-12-19T21:00:00Z")
    private val policy = SessionPolicy(2_592_000L, 604_800L)
    private val hashOne = "1".repeat(64)
    private val hashTwo = "2".repeat(64)
    private val hashThree = "3".repeat(64)

    private fun useCase(
        sessions: AuthSessionRepository,
        generator: RefreshTokenGenerator = SequencedGenerator(hashOne, hashTwo, hashThree),
        users: UserRepository = FixedUsers(user),
        issuer: TokenIssuer = RecordingIssuer(),
        clock: Clock = TestClock(now),
    ): RefreshSessionUseCase = RefreshSessionUseCase(sessions, users, issuer, generator, policy, clock)

    private fun seedSession(
        sessions: InMemorySessions,
        currentHash: String = hashOne,
        usedHashes: Set<String> = emptySet(),
        status: AuthSessionStatus = AuthSessionStatus.ACTIVE,
        absoluteExpiresAt: Instant = now.plusSeconds(policy.absoluteTtlSeconds),
        idleExpiresAt: Instant = now.plusSeconds(policy.idleTtlSeconds),
        at: Instant = now,
    ): AuthSession {
        val session =
            AuthSession(
                id = UUID.randomUUID(),
                userId = user.id,
                status = status,
                currentTokenHash = currentHash,
                usedTokenHashes = usedHashes,
                createdAt = at,
                lastUsedAt = at,
                absoluteExpiresAt = absoluteExpiresAt,
                idleExpiresAt = idleExpiresAt,
                revokedAt = if (status == AuthSessionStatus.REVOKED) at else null,
            )
        sessions.seed(session)
        return session
    }

    @Test
    fun `rotation history is bounded without discarding consumed hashes`() {
        val sessions = InMemorySessions()
        val history = (1..9999).map { it.toString(16).padStart(64, '0') }.toSet()
        val session = seedSession(sessions, usedHashes = history)
        val useCase = useCase(sessions)

        val last = useCase.execute("token-one")
        assertEquals(10_000, last.session.usedTokenHashes.size)
        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-two") }
        assertTrue(session.id in sessions.revokedIds)
    }

    @Test
    fun `valid token rotates the session and issues tokens bound to the same session`() {
        val sessions = InMemorySessions()
        val session = seedSession(sessions)
        val issuer = RecordingIssuer()
        val useCase = useCase(sessions, issuer = issuer)

        val result = useCase.execute("token-one")

        assertEquals(session.id, result.session.id)
        assertEquals(session.id, issuer.issuedSessionId)
        assertEquals("signed-1", result.token.accessToken)
        assertEquals("token-two", result.refreshToken.token)
        assertEquals(hashTwo, result.session.currentTokenHash)
        assertEquals(setOf(hashOne), result.session.usedTokenHashes)
        assertEquals(now.plusSeconds(policy.absoluteTtlSeconds), result.session.absoluteExpiresAt)
        assertEquals(now.plusSeconds(policy.idleTtlSeconds), result.session.idleExpiresAt)
        assertEquals(AuthSessionStatus.ACTIVE, result.session.status)
        // The stored session was rotated.
        assertEquals(hashTwo, sessions.findById(session.id)?.currentTokenHash)
    }

    @Test
    fun `rotation slides the idle deadline but never the absolute one`() {
        val sessions = InMemorySessions()
        val session = seedSession(sessions)
        val clock = TestClock(now.plusSeconds(3600))
        val useCase = useCase(sessions, clock = clock)

        val result = useCase.execute("token-one")

        assertEquals(session.absoluteExpiresAt, result.session.absoluteExpiresAt)
        assertEquals(now.plusSeconds(3600 + policy.idleTtlSeconds), result.session.idleExpiresAt)
        assertEquals(now.plusSeconds(3600), result.session.lastUsedAt)
    }

    @Test
    fun `unknown token is rejected without touching any session`() {
        val sessions = InMemorySessions()
        val session = seedSession(sessions)
        val useCase = useCase(sessions)

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-unknown") }

        assertEquals(hashOne, sessions.findById(session.id)?.currentTokenHash)
        assertTrue(sessions.revokedIds.isEmpty())
    }

    @Test
    fun `presenting an already rotated token revokes the whole session`() {
        val sessions = InMemorySessions()
        val session = seedSession(sessions)
        val useCase = useCase(sessions)

        // First rotation consumes token-one.
        useCase.execute("token-one")
        // The lost-response client presents the consumed token again.
        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        val stored = sessions.findById(session.id)
        assertEquals(AuthSessionStatus.REVOKED, stored?.status)
        assertTrue(session.id in sessions.revokedIds)
    }

    @Test
    fun `revoked session rejects its current token without further state change`() {
        val sessions = InMemorySessions()
        val session =
            seedSession(
                sessions,
                status = AuthSessionStatus.REVOKED,
            )
        val useCase = useCase(sessions)

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        val stored = sessions.findById(session.id)
        assertEquals(AuthSessionStatus.REVOKED, stored?.status)
        assertEquals(hashOne, stored?.currentTokenHash)
        assertTrue(sessions.revokedIds.isEmpty(), "revocation must not repeat")
    }

    @Test
    fun `absolutely expired session is rejected and not rotated`() {
        val sessions = InMemorySessions()
        val session =
            seedSession(
                sessions,
                absoluteExpiresAt = now.minusSeconds(1),
                at = now.minusSeconds(100),
            )
        val useCase = useCase(sessions)

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        assertEquals(hashOne, sessions.findById(session.id)?.currentTokenHash)
    }

    @Test
    fun `idle expired session is rejected and not rotated`() {
        val sessions = InMemorySessions()
        val session =
            seedSession(
                sessions,
                idleExpiresAt = now.minusSeconds(1),
            )
        val useCase = useCase(sessions)

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        assertEquals(hashOne, sessions.findById(session.id)?.currentTokenHash)
    }

    @Test
    fun `session clock retains only BSON milliseconds`() {
        val sessions = InMemorySessions()
        seedSession(sessions)
        val clock = TestClock(now.plusNanos(123_456_789))
        val rotated = useCase(sessions, clock = clock).execute("token-one").session
        assertEquals(now.plusMillis(123), rotated.lastUsedAt)
        assertEquals(now.plusMillis(123).plusSeconds(policy.idleTtlSeconds), rotated.idleExpiresAt)
    }

    @Test
    fun `expiry between read and rotation never triggers replay containment`() {
        val sessions = InMemorySessions()
        val original = seedSession(sessions, idleExpiresAt = now.plusSeconds(1))
        val clock = TestClock(now)
        val users = FixedUsers(user) { clock.instant = now.plusSeconds(1) }
        val refresh = useCase(sessions, users = users, clock = clock)
        assertThrows(InvalidSessionException::class.java) { refresh.execute("token-one") }
        assertTrue(sessions.revokedIds.isEmpty())
        assertEquals(original, sessions.findById(original.id))
    }

    @Test
    fun `deleted user is rejected before consuming the token`() {
        val sessions = InMemorySessions()
        val session = seedSession(sessions)
        val useCase = useCase(sessions, users = FixedUsers(null))

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        assertEquals(hashOne, sessions.findById(session.id)?.currentTokenHash)
        assertTrue(sessions.revokedIds.isEmpty())
    }

    @Test
    fun `losing the atomic rotation race revokes the session`() {
        val sessions = ConcurrentRotateSessions()
        val session = seedSession(sessions)
        val useCase = useCase(sessions)

        assertThrows(InvalidSessionException::class.java) { useCase.execute("token-one") }

        assertEquals(1, sessions.rotations)
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
    }

    @Test
    fun `refresh results do not expose token material in strings`() {
        val sessions = InMemorySessions()
        seedSession(sessions)
        val result = useCase(sessions).execute("token-one")

        val rendered = "${result}\n${result.token}\n${result.refreshToken}\n${result.session}"
        assertFalse(rendered.contains("token-two"))
        assertFalse(rendered.contains(hashTwo))
        assertFalse(rendered.contains(user.email))
        assertTrue(rendered.contains("[REDACTED]"))
        assertNotEquals("token-two", result.session.currentTokenHash)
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
        ): AuthSession? {
            var result: AuthSession? = null
            sessions.computeIfPresent(sessionId) { _, current ->
                val eligible =
                    current.status == AuthSessionStatus.ACTIVE &&
                        current.currentTokenHash == expectedCurrentHash &&
                        (expectedChannel == null || current.channel == expectedChannel) &&
                        current.usedTokenHashes.size < maxRotations &&
                        now.isBefore(current.absoluteExpiresAt) &&
                        now.isBefore(current.idleExpiresAt)
                if (!eligible) {
                    return@computeIfPresent current
                }
                val rotated = current.rotated(newTokenHash, now, idleExpiresAt, maxRotations = maxRotations)
                result = rotated
                rotated
            }
            return result
        }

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

    /** Simulates a concurrent winner rotating the token before this call lands. */
    private class ConcurrentRotateSessions : InMemorySessions() {
        var rotations = 0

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
        ): AuthSession? {
            rotations++
            val current = findById(sessionId) ?: return null
            // The winner already consumed the presented hash.
            seed(current.rotated(newTokenHash, now, idleExpiresAt, maxRotations = maxRotations))
            return null
        }
    }

    private class SequencedGenerator(
        presentedHash: String,
        secondHash: String,
        thirdHash: String,
    ) : RefreshTokenGenerator {
        // The presented token is never re-issued: rotation always moves forward.
        private val rotatable =
            listOf(
                IssuedRefreshToken("token-two", secondHash),
                IssuedRefreshToken("token-three", thirdHash),
            )
        private val knownHashes =
            mapOf(
                "token-one" to presentedHash,
                "token-two" to secondHash,
                "token-three" to thirdHash,
            )
        private var index = 0

        override fun generate(): IssuedRefreshToken = rotatable[index++ % rotatable.size]

        // Unknown tokens hash like the real generator: a deterministic digest
        // that no session presents, so lookups simply miss.
        override fun hash(rawToken: String): String =
            knownHashes[rawToken]
                ?: MessageDigest
                    .getInstance("SHA-256")
                    .digest(rawToken.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
    }

    private class FixedUsers(
        private val persisted: User?,
        private val onLookup: () -> Unit = {},
    ) : UserRepository {
        override fun findById(id: UUID): User? {
            onLookup()
            return persisted?.takeIf { it.id == id }
        }

        override fun findByEmail(email: String): User? = null

        override fun create(user: User): User = throw AssertionError("Unexpected user creation")
    }

    private class RecordingIssuer : TokenIssuer {
        var issuedSessionId: UUID? = null
        private var calls = 0

        override fun issue(
            user: User,
            sessionId: UUID,
        ): IssuedAccessToken {
            calls++
            issuedSessionId = sessionId
            return IssuedAccessToken("signed-$calls", 900L)
        }
    }

    private class TestClock(
        var instant: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = instant
    }
}
