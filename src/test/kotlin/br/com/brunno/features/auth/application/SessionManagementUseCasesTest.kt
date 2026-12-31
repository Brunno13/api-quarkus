package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper
import org.bson.Document
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SessionManagementUseCasesTest {
    private val now = Instant.parse("2026-12-23T18:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val otherUserId = UUID.fromString("22222222-2222-4222-8222-222222222222")

    private fun session(
        owner: UUID = userId,
        lastUsedAt: Instant = now,
        userAgent: String? = "TestAgent/1.0",
        ipAddress: String? = "192.0.2.10",
        hash: String =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .repeat(2),
    ): AuthSession =
        AuthSession
            .open(
                userId = owner,
                currentTokenHash = hash,
                now = lastUsedAt.minusSeconds(60),
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
                userAgent = userAgent,
                ipAddress = ipAddress,
            ).let {
                AuthSession(
                    id = it.id,
                    userId = it.userId,
                    status = it.status,
                    currentTokenHash = it.currentTokenHash,
                    usedTokenHashes = it.usedTokenHashes,
                    createdAt = it.createdAt,
                    lastUsedAt = lastUsedAt,
                    absoluteExpiresAt = it.absoluteExpiresAt,
                    idleExpiresAt = it.idleExpiresAt,
                    revokedAt = it.revokedAt,
                    userAgent = it.userAgent,
                    ipAddress = it.ipAddress,
                )
            }

    @Test
    fun `lists only active sessions of caller ordered by lastUsedAt desc`() {
        val repo = InMemorySessionRepo()
        val older = session(lastUsedAt = now.minusSeconds(120))
        val newer = session(lastUsedAt = now.minusSeconds(10))
        val revoked = session(lastUsedAt = now).revoked(now)
        val otherUser = session(owner = otherUserId, lastUsedAt = now)
        listOf(older, newer, revoked, otherUser).forEach(repo::create)

        val result = ListActiveSessionsUseCase(repo, clock).execute(userId, older.id)

        assertEquals(listOf(newer.id, older.id), result.map { it.id })
    }

    @Test
    fun `list rejects inactive current session`() {
        val repo = InMemorySessionRepo()
        val revoked = session().revoked(now)
        repo.create(revoked)

        assertThrows(SessionNotFoundException::class.java) {
            ListActiveSessionsUseCase(repo, clock).execute(userId, revoked.id)
        }
    }

    @Test
    fun `revoke single session allows self revocation and is idempotent`() {
        val repo = InMemorySessionRepo()
        val current = session()
        val other = session()
        repo.create(current)
        repo.create(other)
        val useCase = RevokeSessionUseCase(repo, clock)

        useCase.execute(userId, current.id, other.id)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(other.id)?.status)
        useCase.execute(userId, current.id, other.id)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(other.id)?.status)

        useCase.execute(userId, current.id, current.id)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(current.id)?.status)
        // Repeating self-revocation remains idempotent.
        useCase.execute(userId, current.id, current.id)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(current.id)?.status)
        // A revoked session must not revoke another session.
        val another = session()
        repo.create(another)
        assertThrows(SessionNotFoundException::class.java) {
            useCase.execute(userId, current.id, another.id)
        }
        assertEquals(AuthSessionStatus.ACTIVE, repo.findById(another.id)?.status)
    }

    @Test
    fun `revoke single session rejects third party and unknown ids`() {
        val repo = InMemorySessionRepo()
        val current = session()
        val thirdParty = session(owner = otherUserId)
        repo.create(current)
        repo.create(thirdParty)
        val useCase = RevokeSessionUseCase(repo, clock)

        assertThrows(SessionNotFoundException::class.java) {
            useCase.execute(userId, current.id, thirdParty.id)
        }
        assertThrows(SessionNotFoundException::class.java) {
            useCase.execute(userId, current.id, UUID.randomUUID())
        }
        assertEquals(AuthSessionStatus.ACTIVE, repo.findById(thirdParty.id)?.status)
    }

    @Test
    fun `revoke all sessions preserves current unless includeCurrent is true`() {
        val repo = InMemorySessionRepo()
        val current = session()
        val other1 = session()
        val other2 = session()
        val thirdParty = session(owner = otherUserId)
        listOf(current, other1, other2, thirdParty).forEach(repo::create)
        val useCase = RevokeAllSessionsUseCase(repo, clock)

        useCase.execute(userId, current.id, includeCurrent = false)
        assertEquals(AuthSessionStatus.ACTIVE, repo.findById(current.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(other1.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(other2.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, repo.findById(thirdParty.id)?.status)

        useCase.execute(userId, current.id, includeCurrent = true)
        assertEquals(AuthSessionStatus.REVOKED, repo.findById(current.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, repo.findById(thirdParty.id)?.status)
    }

    @Test
    fun `sanitizes userAgent and ipAddress`() {
        val rawUa = "  Mozilla/5.0\r\nEvil\u0000 " + "a".repeat(300)
        val sanitizedUa = AuthSession.sanitizeUserAgent(rawUa)
        assertTrue(sanitizedUa != null && sanitizedUa.length == AuthSession.MAX_USER_AGENT_LENGTH)
        assertTrue(sanitizedUa!!.none(Char::isISOControl))
        assertNull(AuthSession.sanitizeUserAgent(" \r\n\t "))
        assertNull(AuthSession.sanitizeIpAddress("a".repeat(65)))
        assertEquals("192.0.2.1", AuthSession.sanitizeIpAddress(" 192.0.2.1 "))
    }

    @Test
    fun `mapper supports legacy documents without metadata and rejects non-string values`() {
        val id = UUID.randomUUID()
        val doc =
            Document("_id", id.toString())
                .append("userId", userId.toString())
                .append("status", "ACTIVE")
                .append("currentTokenHash", "a".repeat(64))
                .append("usedTokenHashes", emptyList<String>())
                .append("createdAt", Date.from(now.minusSeconds(60)))
                .append("lastUsedAt", Date.from(now))
                .append("absoluteExpiresAt", Date.from(now.plusSeconds(3600)))
                .append("idleExpiresAt", Date.from(now.plusSeconds(1800)))

        val mapped = MongoAuthSessionMapper.toDomain(doc)
        assertNull(mapped.userAgent)
        assertNull(mapped.ipAddress)

        doc.append("userAgent", 123)
        assertThrows(IllegalArgumentException::class.java) {
            MongoAuthSessionMapper.toDomain(doc)
        }
    }

    private class InMemorySessionRepo : AuthSessionRepository {
        private val store = ConcurrentHashMap<UUID, AuthSession>()

        override fun create(session: AuthSession): AuthSession = session.also { store[it.id] = it }

        override fun findById(id: UUID): AuthSession? = store[id]

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> = store.values.filter { it.userId == userId && it.isActiveAt(now) }

        override fun findByTokenHash(tokenHash: String): AuthSession? =
            store.values.firstOrNull { it.currentTokenHash == tokenHash || tokenHash in it.usedTokenHashes }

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
            store.computeIfPresent(sessionId) { _, existing ->
                if (existing.status == AuthSessionStatus.ACTIVE) {
                    changed = true
                    existing.revoked(now)
                } else {
                    existing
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
