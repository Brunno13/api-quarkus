package br.com.brunno.features.auth.infrastructure

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Keeps email/IP out of MongoDB identifiers. The production secret must be
 * external, stable across replicas and at least 256 bits of random material.
 * Never reuse this secret as a JWT signing key or emit it in logs.
 */
internal class LoginRateLimitKeyHasher(
    secret: ByteArray,
) {
    private val key =
        secret.copyOf().also {
            require(it.size >= 32) { "Rate-limit HMAC key must contain at least 32 bytes" }
        }

    // Compare effective MAC keys, including equivalent zero-padded encodings.
    fun equivalentTo(other: LoginRateLimitKeyHasher): Boolean =
        MessageDigest.isEqual(digest("rotation-check"), other.digest("rotation-check"))

    fun keyFor(
        dimension: String,
        identifier: String,
        bucket: Long,
    ): String {
        require(dimension == "identity" || dimension == "origin") {
            "Unsupported rate-limit dimension"
        }
        require(identifier.isNotBlank()) { "Rate-limit identifier must not be blank" }

        val digest = digest("v1\u0000$dimension\u0000$identifier")
        return "v1:$dimension:$bucket:${HexFormat.of().formatHex(digest)}"
    }

    private fun digest(value: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(value.toByteArray(StandardCharsets.UTF_8))
    }
}
