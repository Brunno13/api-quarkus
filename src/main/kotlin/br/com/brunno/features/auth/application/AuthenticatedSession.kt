package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.users.domain.User

/** Application result, not an HTTP DTO. Shared by login and session rotation. */
class AuthenticatedSession(
    val user: User,
    val token: IssuedAccessToken,
    val session: AuthSession,
    val refreshToken: IssuedRefreshToken,
) {
    override fun toString(): String = "AuthenticatedSession(user=[REDACTED], token=[REDACTED], refresh=[REDACTED])"
}

/** Application result of the identity restoration check, not an HTTP DTO. */
class CurrentSession(
    val user: User,
    val session: AuthSession,
    val idleTimeoutSeconds: Long = SessionPolicy.DEFAULT_IDLE_TTL_SECONDS,
) {
    override fun toString(): String = "CurrentSession(user=[REDACTED], session=[REDACTED])"
}
