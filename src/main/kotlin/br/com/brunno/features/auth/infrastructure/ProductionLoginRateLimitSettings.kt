package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.LoginRateLimitPolicy
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/**
 * Validated runtime settings for the production login limiter. There is no
 * embedded/default HMAC key and none of the failure messages prints its value.
 * The CLI bootstrap can run without these settings because it never resolves
 * the production LoginAttemptRateLimiter bean.
 */
internal class ProductionLoginRateLimitSettings private constructor(
    val policy: LoginRateLimitPolicy,
    private val current: LoginRateLimitKeyHasher,
    private val rotation: Rotation?,
) {
    private class Rotation(
        val startsAt: Long,
        val next: LoginRateLimitKeyHasher,
    )

    // Every replica selects the same key for the entire lifetime of a given bucket.
    fun hasherFor(windowStartSeconds: Long): LoginRateLimitKeyHasher =
        if (rotation != null && windowStartSeconds >= rotation.startsAt) rotation.next else current

    override fun toString(): String = "ProductionLoginRateLimitSettings(policy=$policy, keys=[REDACTED])"

    companion object {
        fun parse(
            encodedSecret: String?,
            policy: LoginRateLimitPolicy,
            encodedNextSecret: String? = null,
            switchAt: String? = null,
        ): ProductionLoginRateLimitSettings {
            val current = decodeKey(encodedSecret)
            require((encodedNextSecret == null) == (switchAt == null)) {
                "Configure the next login rate-limit HMAC key and UTC switch time together"
            }
            val rotation =
                switchAt?.let {
                    val next = decodeKey(encodedNextSecret)
                    require(!current.equivalentTo(next)) { "Login rate-limit HMAC keys must be distinct" }
                    Rotation(parseSwitchTime(it), next)
                }
            return ProductionLoginRateLimitSettings(policy, current, rotation)
        }

        private fun parseSwitchTime(value: String): Long {
            val format = "YYYY-MM-DDTHH:mm:ssZ"
            val message = "Login rate-limit HMAC switch time must be UTC in $format format"
            require(value.length == format.length) { message }
            val instant =
                try {
                    Instant.parse(value)
                } catch (_: DateTimeParseException) {
                    throw IllegalArgumentException(message)
                }
            require(instant.nano == 0 && instant.toString() == value) { message }
            return instant.epochSecond
        }

        private fun decodeKey(encodedSecret: String?): LoginRateLimitKeyHasher {
            val text = encodedSecret?.trim()
            require(!text.isNullOrEmpty()) {
                "Login rate-limit HMAC key is not configured"
            }
            // Keep accidental oversized environment values out of the decoder.
            require(text.length <= 172) {
                "Login rate-limit HMAC key encoding is invalid"
            }
            val decoded =
                try {
                    Base64.getDecoder().decode(text)
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("Login rate-limit HMAC key encoding is invalid")
                }
            try {
                require(decoded.size in 32..128) {
                    "Login rate-limit HMAC key must contain 32 to 128 bytes"
                }
                return LoginRateLimitKeyHasher(decoded)
            } finally {
                decoded.fill(0)
            }
        }
    }
}
