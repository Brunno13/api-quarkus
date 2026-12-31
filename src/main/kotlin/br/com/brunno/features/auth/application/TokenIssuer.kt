package br.com.brunno.features.auth.application

import br.com.brunno.features.users.domain.User
import java.util.UUID

/** Implementations sign tokens using an externally managed key. */
interface TokenIssuer {
    /** Issues the access token bound to [sessionId] through the `sid` claim. */
    fun issue(
        user: User,
        sessionId: UUID,
    ): IssuedAccessToken

    /** Issues an access token bound to [sessionId] with an explicit lifetime in seconds. */
    fun issue(
        user: User,
        sessionId: UUID,
        ttlSeconds: Long,
    ): IssuedAccessToken = issue(user, sessionId)
}

class IssuedAccessToken(
    val accessToken: String,
    val expiresInSeconds: Long,
) {
    init {
        require(accessToken.isNotBlank()) { "Access token must not be blank" }
        require(expiresInSeconds > 0) { "Access token lifetime must be positive" }
    }

    override fun toString(): String = "IssuedAccessToken(accessToken=[REDACTED], expiresInSeconds=$expiresInSeconds)"
}
