package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarChangeRateLimitPolicy
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/**
 * Validated runtime configuration for the production avatar rate limiter.
 * Supports a dedicated HMAC secret with automatic fallback to the shared
 * production rate-limit HMAC secret (and its planned rotation) without ever
 * embedding a default key or printing key material in logs/exceptions.
 */
internal class ProductionAvatarRateLimitSettings private constructor(
    val policy: AvatarChangeRateLimitPolicy,
    private val primaryHasher: AvatarRateLimitKeyHasher,
    private val scheduledRotation: ScheduledRotation?,
) {
    private class ScheduledRotation(
        val switchEpochSeconds: Long,
        val successorHasher: AvatarRateLimitKeyHasher,
    )

    fun selectHasher(windowStartEpochSeconds: Long): AvatarRateLimitKeyHasher =
        if (scheduledRotation != null && windowStartEpochSeconds >= scheduledRotation.switchEpochSeconds) {
            scheduledRotation.successorHasher
        } else {
            primaryHasher
        }

    override fun toString(): String = "ProductionAvatarRateLimitSettings(policy=$policy, secrets=[REDACTED])"

    companion object {
        private const val MAX_BASE64_LENGTH: Int = 172
        private const val MIN_SECRET_BYTES: Int = 32
        private const val MAX_SECRET_BYTES: Int = 128
        private const val UTC_TIMESTAMP_FORMAT: String = "YYYY-MM-DDTHH:mm:ssZ"

        fun parse(
            policy: AvatarChangeRateLimitPolicy,
            dedicatedSecret: String? = null,
            dedicatedNextSecret: String? = null,
            dedicatedSwitchAt: String? = null,
            fallbackSecret: String? = null,
            fallbackNextSecret: String? = null,
            fallbackSwitchAt: String? = null,
        ): ProductionAvatarRateLimitSettings {
            val hasDedicatedCurrent = !dedicatedSecret.isNullOrBlank()
            val hasDedicatedRotation = !dedicatedNextSecret.isNullOrBlank() || !dedicatedSwitchAt.isNullOrBlank()
            require(hasDedicatedCurrent || !hasDedicatedRotation) {
                "Configure the dedicated avatar rate-limit HMAC key before configuring its rotation"
            }

            val activeSecret = if (hasDedicatedCurrent) dedicatedSecret else fallbackSecret
            val activeNextSecret = if (hasDedicatedCurrent) dedicatedNextSecret else fallbackNextSecret
            val activeSwitchAt = if (hasDedicatedCurrent) dedicatedSwitchAt else fallbackSwitchAt

            val primary = decodeSecret(activeSecret)
            val nextTrimmed = activeNextSecret?.trim()?.takeIf { it.isNotEmpty() }
            val switchTrimmed = activeSwitchAt?.trim()?.takeIf { it.isNotEmpty() }
            require((nextTrimmed == null) == (switchTrimmed == null)) {
                "Configure the next avatar rate-limit HMAC key and UTC switch time together"
            }

            val rotation =
                switchTrimmed?.let { rawTime ->
                    val successor = decodeSecret(nextTrimmed)
                    require(!primary.matchesKey(successor)) {
                        "Avatar rate-limit HMAC keys must be distinct"
                    }
                    ScheduledRotation(parseUtcSwitchInstant(rawTime), successor)
                }

            return ProductionAvatarRateLimitSettings(policy, primary, rotation)
        }

        private fun parseUtcSwitchInstant(raw: String): Long {
            val errorMsg = "Avatar rate-limit HMAC switch time must be UTC in $UTC_TIMESTAMP_FORMAT format"
            require(raw.length == UTC_TIMESTAMP_FORMAT.length) { errorMsg }
            val parsed =
                try {
                    Instant.parse(raw)
                } catch (_: DateTimeParseException) {
                    throw IllegalArgumentException(errorMsg)
                }
            require(parsed.nano == 0 && parsed.toString() == raw) { errorMsg }
            return parsed.epochSecond
        }

        private fun decodeSecret(raw: String?): AvatarRateLimitKeyHasher {
            val cleaned = raw?.trim()
            require(!cleaned.isNullOrEmpty()) {
                "Avatar rate-limit HMAC key is not configured"
            }
            require(cleaned.length <= MAX_BASE64_LENGTH) {
                "Avatar rate-limit HMAC key encoding is invalid"
            }
            val material =
                try {
                    Base64.getDecoder().decode(cleaned)
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("Avatar rate-limit HMAC key encoding is invalid")
                }
            try {
                require(material.size in MIN_SECRET_BYTES..MAX_SECRET_BYTES) {
                    "Avatar rate-limit HMAC key must contain $MIN_SECRET_BYTES to $MAX_SECRET_BYTES bytes"
                }
                return AvatarRateLimitKeyHasher(material)
            } finally {
                material.fill(0)
            }
        }
    }
}
