package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionStatus
import org.bson.Document
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Date
import java.util.UUID

class MongoAuthSessionMapperTest {
    private val sessionId = UUID.fromString("00000000-0000-0000-0000-000000000123")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000456")
    private val now = Instant.parse("2026-12-19T21:00:00Z")
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun session(
        status: AuthSessionStatus = AuthSessionStatus.ACTIVE,
        usedHashes: Set<String> = emptySet(),
        revokedAt: Instant? = null,
    ): AuthSession =
        AuthSession(
            id = sessionId,
            userId = userId,
            status = status,
            currentTokenHash = hashA,
            usedTokenHashes = usedHashes,
            createdAt = now,
            lastUsedAt = now,
            absoluteExpiresAt = now.plusSeconds(2_592_000L),
            idleExpiresAt = now.plusSeconds(604_800L),
            revokedAt = revokedAt,
        )

    @Test
    fun `round trip preserves every field of an active session`() {
        val original = session()

        val document = MongoAuthSessionMapper.toDocument(original)
        val restored = MongoAuthSessionMapper.toDomain(document)

        assertEquals(original.id, restored.id)
        assertEquals(original.userId, restored.userId)
        assertEquals(original.status, restored.status)
        assertEquals(original.currentTokenHash, restored.currentTokenHash)
        assertEquals(original.usedTokenHashes, restored.usedTokenHashes)
        assertEquals(original.createdAt, restored.createdAt)
        assertEquals(original.lastUsedAt, restored.lastUsedAt)
        assertEquals(original.absoluteExpiresAt, restored.absoluteExpiresAt)
        assertEquals(original.idleExpiresAt, restored.idleExpiresAt)
        assertNull(restored.revokedAt)
    }

    @Test
    fun `round trip preserves a revoked session with its used-hash chain`() {
        val revokedAt = now.plusSeconds(3600)
        val original =
            session(
                status = AuthSessionStatus.REVOKED,
                usedHashes = setOf(hashB),
                revokedAt = revokedAt,
            )

        val restored = MongoAuthSessionMapper.toDomain(MongoAuthSessionMapper.toDocument(original))

        assertEquals(AuthSessionStatus.REVOKED, restored.status)
        assertEquals(setOf(hashB), restored.usedTokenHashes)
        assertEquals(revokedAt, restored.revokedAt)
    }

    @Test
    fun `round trip preserves WEB channel and maps legacy documents without channel to MOBILE`() {
        val web =
            AuthSession(
                id = sessionId,
                userId = userId,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = hashA,
                usedTokenHashes = emptySet(),
                createdAt = now,
                lastUsedAt = now,
                absoluteExpiresAt = now.plusSeconds(28_800L),
                idleExpiresAt = now.plusSeconds(1_800L),
                revokedAt = null,
                channel = AuthSessionChannel.WEB,
            )
        val doc = MongoAuthSessionMapper.toDocument(web)
        assertEquals("WEB", doc[MongoAuthSessionMapper.CHANNEL_FIELD])
        assertEquals(AuthSessionChannel.WEB, MongoAuthSessionMapper.toDomain(doc).channel)

        val legacy = MongoAuthSessionMapper.toDocument(session())
        legacy.remove(MongoAuthSessionMapper.CHANNEL_FIELD)
        assertEquals(AuthSessionChannel.MOBILE, MongoAuthSessionMapper.toDomain(legacy).channel)

        assertInvalid(MongoAuthSessionMapper.CHANNEL_FIELD, "DESKTOP")
        assertInvalid(MongoAuthSessionMapper.CHANNEL_FIELD, 99)
    }

    @Test
    fun `document shape matches the migration contract`() {
        val document = MongoAuthSessionMapper.toDocument(session())

        assertEquals(sessionId.toString(), document[MongoAuthSessionMapper.ID_FIELD])
        assertEquals(userId.toString(), document[MongoAuthSessionMapper.USER_ID_FIELD])
        assertEquals("ACTIVE", document[MongoAuthSessionMapper.STATUS_FIELD])
        assertEquals(hashA, document[MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD])
        assertTrue(document[MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD] is List<*>)
        assertTrue(document[MongoAuthSessionMapper.CREATED_AT_FIELD] is Date)
        assertTrue(document[MongoAuthSessionMapper.LAST_USED_AT_FIELD] is Date)
        assertTrue(document[MongoAuthSessionMapper.ABSOLUTE_EXPIRES_AT_FIELD] is Date)
        assertTrue(document[MongoAuthSessionMapper.IDLE_EXPIRES_AT_FIELD] is Date)
        assertFalse(document.containsKey(MongoAuthSessionMapper.REVOKED_AT_FIELD))
    }

    @Test
    fun `session identifiers must be canonical lowercase UUIDs`() {
        for (bad in listOf("0-0-0-0-123", "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", " $userId", "invalid")) {
            assertInvalid("_id", bad)
            assertInvalid("userId", bad)
        }
    }

    @Test
    fun `malformed documents fail closed`() {
        assertInvalid(MongoAuthSessionMapper.ID_FIELD, "not-a-uuid")
        assertInvalid(MongoAuthSessionMapper.USER_ID_FIELD, "not-a-uuid")
        assertInvalid(MongoAuthSessionMapper.STATUS_FIELD, "SUSPENDED")
        assertInvalid(MongoAuthSessionMapper.STATUS_FIELD, 7)
        assertInvalid(MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD, "A".repeat(64))
        assertInvalid(MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD, "a".repeat(63))
        assertInvalid(MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD, 42)
        assertInvalid(MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD, "not-a-list")
        assertInvalid(MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD, listOf("nope"))
        assertInvalid(MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD, listOf(1, 2))
        assertInvalid(MongoAuthSessionMapper.CREATED_AT_FIELD, "2026-12-19T21:00:00Z")
        assertInvalid(MongoAuthSessionMapper.LAST_USED_AT_FIELD, now)
        assertInvalid(MongoAuthSessionMapper.ABSOLUTE_EXPIRES_AT_FIELD, 0L)
        assertInvalid(MongoAuthSessionMapper.IDLE_EXPIRES_AT_FIELD, now)
    }

    @Test
    fun `revoked status without revocation instant fails closed`() {
        val document =
            Document(MongoAuthSessionMapper.ID_FIELD, sessionId.toString())
                .append(MongoAuthSessionMapper.USER_ID_FIELD, userId.toString())
                .append(MongoAuthSessionMapper.STATUS_FIELD, "REVOKED")
                .append(MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD, hashA)
                .append(MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD, emptyList<String>())
                .append(MongoAuthSessionMapper.CREATED_AT_FIELD, Date.from(now))
                .append(MongoAuthSessionMapper.LAST_USED_AT_FIELD, Date.from(now))
                .append(MongoAuthSessionMapper.ABSOLUTE_EXPIRES_AT_FIELD, Date.from(now.plusSeconds(60)))
                .append(MongoAuthSessionMapper.IDLE_EXPIRES_AT_FIELD, Date.from(now.plusSeconds(30)))

        assertThrows(IllegalArgumentException::class.java) {
            MongoAuthSessionMapper.toDomain(document)
        }
    }

    private fun assertInvalid(
        field: String,
        value: Any?,
    ) {
        val document = MongoAuthSessionMapper.toDocument(session())
        document.append(field, value)
        assertThrows(RuntimeException::class.java) {
            MongoAuthSessionMapper.toDomain(document)
        }
    }
}
