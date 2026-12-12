package br.com.brunno.features.auth.infrastructure

import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** Immutable startup snapshot. A token header can only select a configured key. */
internal class RsaVerificationKeys(
    active: RSAPublicKey,
    secondary: RSAPublicKey? = null,
) {
    val activeId = fingerprint(active)
    private val keys =
        buildMap {
            put(activeId, active)
            if (secondary != null) {
                require(active.modulus != secondary.modulus) { "JWT verification keys must be distinct" }
                put(fingerprint(secondary), secondary)
            }
        }

    operator fun get(keyId: String): RSAPublicKey? = keys[keyId]

    private fun fingerprint(key: RSAPublicKey): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(key.encoded),
        )
}
