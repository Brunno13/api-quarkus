package br.com.brunno.features.users.infrastructure

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pseudonymizes user IDs and client IPs in avatar rate-limit window keys using
 * a distinct domain prefix ("avatar-v1") so reusing the production HMAC secret
 * cannot collide with login rate-limit buckets.
 */
internal class AvatarRateLimitKeyHasher(
    rawSecret: ByteArray,
) {
    private val secretKeyBytes =
        rawSecret.copyOf().also {
            require(it.size >= MIN_KEY_BYTES) {
                "Avatar rate-limit HMAC key must contain at least $MIN_KEY_BYTES bytes"
            }
        }

    fun matchesKey(other: AvatarRateLimitKeyHasher): Boolean =
        MessageDigest.isEqual(
            computeMac("avatar-rotation-probe"),
            other.computeMac("avatar-rotation-probe"),
        )

    fun bucketKey(
        scope: String,
        subject: String,
        windowIndex: Long,
    ): String {
        require(scope == SCOPE_USER || scope == SCOPE_ORIGIN) {
            "Unsupported avatar rate-limit scope"
        }
        require(subject.isNotBlank()) {
            "Avatar rate-limit subject must not be blank"
        }

        val tag = HexFormat.of().formatHex(computeMac("$KEY_PREFIX\u0000$scope\u0000$subject"))
        return "$KEY_PREFIX:$scope:$windowIndex:$tag"
    }

    private fun computeMac(payload: String): ByteArray {
        val hmac = Mac.getInstance(HMAC_ALGORITHM)
        hmac.init(SecretKeySpec(secretKeyBytes, HMAC_ALGORITHM))
        return hmac.doFinal(payload.toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        const val SCOPE_USER: String = "user"
        const val SCOPE_ORIGIN: String = "origin"
        const val KEY_PREFIX: String = "avatar-v1"
        private const val MIN_KEY_BYTES: Int = 32
        private const val HMAC_ALGORITHM: String = "HmacSHA256"
    }
}
