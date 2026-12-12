package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.LoginRateLimitPolicy
import br.com.brunno.features.auth.application.LoginRateLimitQuota
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64

class ProductionLoginRateLimitSettingsTest {
    private val secret = ByteArray(32) { (it + 3).toByte() }
    private val encoded = Base64.getEncoder().encodeToString(secret)

    private val next = ByteArray(64) { (it + 1).toByte() }
    private val nextEncoded = Base64.getEncoder().encodeToString(next)
    private val switchAt = "2030-03-15T12:01:00Z"
    private val boundary = Instant.parse(switchAt).epochSecond

    private fun parse(
        key: String? = encoded,
        identityMax: Int = 5,
        identityWindow: Long = 300,
        originMax: Int = 30,
        originWindow: Long = 60,
    ) = ProductionLoginRateLimitSettings.parse(
        key,
        LoginRateLimitPolicy(
            LoginRateLimitQuota(identityMax, identityWindow),
            LoginRateLimitQuota(originMax, originWindow),
        ),
    )

    @Test
    fun `valid external key and quotas produce the expected policy`() {
        val settings = parse()
        assertEquals(5, settings.policy.perIdentity.maxAttempts)
        assertEquals(300L, settings.policy.perIdentity.windowSeconds)
        assertEquals(30, settings.policy.perOrigin.maxAttempts)
        assertEquals(60L, settings.policy.perOrigin.windowSeconds)
        assertTrue(settings.hasherFor(boundary).equivalentTo(LoginRateLimitKeyHasher(secret)))
    }

    @Test
    fun `missing secret fails closed`() {
        val failure =
            assertThrows(IllegalArgumentException::class.java) {
                parse(key = null)
            }
        assertEquals("Login rate-limit HMAC key is not configured", failure.message)
    }

    @Test
    fun `blank secret fails closed`() {
        assertThrows(IllegalArgumentException::class.java) { parse(key = "   ") }
    }

    @Test
    fun `malformed base64 secret fails without echoing its contents`() {
        val invalid = "SENSITIVE_NOT_BASE64!"
        val failure =
            assertThrows(IllegalArgumentException::class.java) {
                parse(key = invalid)
            }
        assertEquals("Login rate-limit HMAC key encoding is invalid", failure.message)
        assertFalse(failure.toString().contains(invalid))
    }

    @Test
    fun `HMAC key shorter than 256 bits is rejected`() {
        val short = Base64.getEncoder().encodeToString(ByteArray(31))
        assertThrows(IllegalArgumentException::class.java) { parse(key = short) }
    }

    @Test
    fun `oversized key is rejected`() {
        val long = Base64.getEncoder().encodeToString(ByteArray(129))
        assertThrows(IllegalArgumentException::class.java) { parse(key = long) }
    }

    @Test
    fun `invalid identity quota is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            parse(identityMax = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse(identityWindow = 86_401)
        }
    }

    @Test
    fun `invalid origin quota is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            parse(originMax = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse(originWindow = 0)
        }
    }

    @Test
    fun `rotation selects one key per window including the exact switch boundary`() {
        val settings = rotation(nextEncoded, switchAt)
        val current = LoginRateLimitKeyHasher(secret)
        val scheduled = LoginRateLimitKeyHasher(next)
        assertTrue(settings.hasherFor(boundary - 1).equivalentTo(current))
        assertTrue(settings.hasherFor(boundary).equivalentTo(scheduled))
        assertTrue(settings.hasherFor(boundary + 1).equivalentTo(scheduled))
        assertTrue(settings.hasherFor(boundary - 1).equivalentTo(current))
        assertFalse(settings.hasherFor(boundary).equivalentTo(current))
        assertTrue(settings.toString().contains("[REDACTED]"))
        assertFalse(settings.toString().contains(encoded))
        assertFalse(settings.toString().contains(nextEncoded))
    }

    @Test
    fun `rotation requires both settings and a distinct valid next key`() {
        val padded = Base64.getEncoder().encodeToString(secret + byteArrayOf(0))
        val short = Base64.getEncoder().encodeToString(ByteArray(31))
        val oversized = Base64.getEncoder().encodeToString(ByteArray(129))
        for (key in listOf(null, " ", "invalid!", encoded, padded, short, oversized)) {
            val failure = assertThrows(IllegalArgumentException::class.java) { rotation(key, switchAt) }
            if (!key.isNullOrBlank()) assertFalse(failure.toString().contains(key))
        }
    }

    @Test
    fun `missing malformed or non UTC switch time fails without exposing configuration`() {
        for (time in listOf(null, "", "invalid!", "2030-03-15T12:01:00+01:00", "2030-03-15T12:01:00.9Z")) {
            val failure = assertThrows(IllegalArgumentException::class.java) { rotation(nextEncoded, time) }
            assertFalse(failure.toString().contains(nextEncoded))
            if (!time.isNullOrBlank()) assertFalse(failure.toString().contains(time))
        }
    }

    private fun rotation(
        nextKey: String?,
        time: String?,
    ) = ProductionLoginRateLimitSettings.parse(encoded, parse().policy, nextKey, time)
}
