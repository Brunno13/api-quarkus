package br.com.brunno.features.users.infrastructure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AvatarRateLimitKeyHasherTest {
    private val keyA = ByteArray(32) { (it + 11).toByte() }
    private val keyB = ByteArray(32) { (it + 22).toByte() }

    @Test
    fun `bucketKey is deterministic and hides raw user ID and IP`() {
        val hasher = AvatarRateLimitKeyHasher(keyA)
        val userId = "00000000-0000-0000-0000-000000000101"
        val ip = "198.51.100.77"

        val userKey = hasher.bucketKey("user", userId, 42L)
        val originKey = hasher.bucketKey("origin", ip, 42L)

        assertEquals(userKey, hasher.bucketKey("user", userId, 42L))
        assertTrue(userKey.startsWith("avatar-v1:user:42:"))
        assertTrue(originKey.startsWith("avatar-v1:origin:42:"))
        assertFalse(userKey.contains(userId))
        assertFalse(originKey.contains(ip))
        assertNotEquals(userKey, hasher.bucketKey("user", userId, 43L))
        assertNotEquals(userKey, AvatarRateLimitKeyHasher(keyB).bucketKey("user", userId, 42L))
    }

    @Test
    fun `matchesKey distinguishes equivalent and distinct secrets`() {
        val first = AvatarRateLimitKeyHasher(keyA)
        val copy = AvatarRateLimitKeyHasher(keyA.copyOf())
        val other = AvatarRateLimitKeyHasher(keyB)

        assertTrue(first.matchesKey(copy))
        assertFalse(first.matchesKey(other))
    }

    @Test
    fun `rejects short secrets unsupported scopes and blank subjects`() {
        assertThrows(IllegalArgumentException::class.java) { AvatarRateLimitKeyHasher(ByteArray(31)) }
        val hasher = AvatarRateLimitKeyHasher(keyA)
        assertThrows(IllegalArgumentException::class.java) { hasher.bucketKey("identity", "abc", 1L) }
        assertThrows(IllegalArgumentException::class.java) { hasher.bucketKey("user", "  ", 1L) }
    }
}
