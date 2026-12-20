package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.IssuedRefreshToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.security.SecureRandom

class RandomRefreshTokenGeneratorTest {
    private val generator = RandomRefreshTokenGenerator()

    @Test
    fun `generated tokens are opaque base64url values with a distinct SHA-256 hash`() {
        val issued = generator.generate()

        assertEquals(43, issued.token.length, "256 bits Base64 URL-encoded without padding")
        assertTrue(issued.token.matches(Regex("[A-Za-z0-9_-]+")), "token charset")
        assertEquals(64, issued.tokenHash.length)
        assertTrue(issued.tokenHash.matches(Regex("[0-9a-f]+")), "hash is lowercase hex")
        assertNotEquals(issued.token, issued.tokenHash)
        assertEquals(expectedHash(issued.token), issued.tokenHash)
    }

    @Test
    fun `hash matches the published SHA-256 test vector and is deterministic`() {
        // FIPS 180-4 sample: SHA-256("abc").
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            generator.hash("abc"),
        )
        assertEquals(generator.hash("abc"), generator.hash("abc"))
        assertNotEquals(generator.hash("abc"), generator.hash("abd"))
    }

    @Test
    fun `hashing is deterministic and lossless for non-ASCII input`() {
        val accented = "tökén-é-ü"
        assertEquals(generator.hash(accented), generator.hash(accented))
        // A lossy single-byte encoding would collapse these distinct inputs
        // to the same digest.
        assertNotEquals(generator.hash("é"), generator.hash("e"))
        assertNotEquals(generator.hash("ö"), generator.hash("o"))
    }

    @Test
    fun `generated tokens do not repeat across many generations`() {
        val tokens = mutableSetOf<String>()
        val hashes = mutableSetOf<String>()
        repeat(2_000) {
            val issued = generator.generate()
            assertTrue(tokens.add(issued.token), "token repetition")
            assertTrue(hashes.add(issued.tokenHash), "hash repetition")
        }
        assertEquals(2_000, tokens.size)
    }

    @Test
    fun `hashing enforces the request size boundary`() {
        assertThrows(IllegalArgumentException::class.java) { generator.hash(" ") }
        assertThrows(IllegalArgumentException::class.java) { generator.hash("a".repeat(129)) }
        assertEquals(64, generator.hash("a".repeat(128)).length)
    }

    @Test
    fun `issued token rejects blank or equal token and hash`() {
        assertThrows(IllegalArgumentException::class.java) {
            IssuedRefreshToken(" ", "a".repeat(64))
        }
        assertThrows(IllegalArgumentException::class.java) {
            IssuedRefreshToken("token", " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            IssuedRefreshToken("same", "same")
        }
    }

    @Test
    fun `a seeded secure random produces the documented format`() {
        // Deterministic bytes through a fixed-seed wrapper keep the test reproducible.
        val seeded = RandomRefreshTokenGenerator(FixedSeedRandom(7))
        val first = seeded.generate()
        val second = seeded.generate()

        assertNotEquals(first.token, second.token)
        assertEquals(expectedHash(first.token), first.tokenHash)
    }

    private fun expectedHash(rawToken: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(rawToken.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private class FixedSeedRandom(
        seed: Long,
    ) : SecureRandom() {
        private val random = java.util.Random(seed)

        override fun nextBytes(bytes: ByteArray) {
            random.nextBytes(bytes)
        }
    }
}
