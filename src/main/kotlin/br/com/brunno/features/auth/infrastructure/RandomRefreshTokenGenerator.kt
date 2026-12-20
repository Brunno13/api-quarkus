package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.IssuedRefreshToken
import br.com.brunno.features.auth.application.RefreshTokenGenerator
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * 256-bit opaque refresh tokens, Base64 URL-encoded without padding.
 * Only the SHA-256 hash of the raw token is persisted; hashing accepts any
 * presentation up to the request size limit, using a lossless encoding.
 */
class RandomRefreshTokenGenerator(
    private val secureRandom: SecureRandom = SecureRandom(),
) : RefreshTokenGenerator {
    override fun generate(): IssuedRefreshToken {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return IssuedRefreshToken(token, hash(token))
    }

    override fun hash(rawToken: String): String {
        require(rawToken.isNotBlank() && rawToken.length <= MAX_RAW_TOKEN_LENGTH) {
            "Refresh token must be between 1 and $MAX_RAW_TOKEN_LENGTH characters"
        }
        val digest =
            MessageDigest
                .getInstance(SHA_256)
                .digest(rawToken.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    companion object {
        private const val TOKEN_BYTES = 32
        private const val MAX_RAW_TOKEN_LENGTH = 128
        private const val SHA_256 = "SHA-256"
    }
}
