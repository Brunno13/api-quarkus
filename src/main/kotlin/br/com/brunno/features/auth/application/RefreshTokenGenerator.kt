package br.com.brunno.features.auth.application

/**
 * Generates opaque refresh tokens and maps raw tokens to their storage hash.
 * Only the hash is persisted; the raw token is returned to the client once.
 */
interface RefreshTokenGenerator {
    fun generate(): IssuedRefreshToken

    /** Deterministic storage hash of a raw token. */
    fun hash(rawToken: String): String
}

class IssuedRefreshToken(
    val token: String,
    val tokenHash: String,
) {
    init {
        require(token.isNotBlank()) { "Refresh token must not be blank" }
        require(tokenHash.isNotBlank()) { "Refresh token hash must not be blank" }
        require(tokenHash != token) { "Refresh token hash must differ from the token" }
    }

    override fun toString(): String = "IssuedRefreshToken(token=[REDACTED], tokenHash=[REDACTED])"
}
