package br.com.brunno.features.auth.api.dto

import br.com.brunno.features.auth.application.AuthenticatedSession
import br.com.brunno.features.users.domain.User
import org.eclipse.microprofile.openapi.annotations.media.Schema

/** Separate from the dev/test mock DTO, whose user ID is a Long. */
data class PersistedLoginResponse(
    @field:Schema(description = "Reusable access JWT for the Authorization header. Never log this value.")
    val accessToken: String,
    @field:Schema(enumeration = ["Bearer"])
    val tokenType: String,
    @field:Schema(
        description = "Lifetime in seconds from issuance. Requests do not extend expiration.",
        minimum = "1",
        maximum = "3600",
    )
    val expiresIn: Long,
    @field:Schema(
        description =
            "Opaque refresh token bound to a server-side session. Rotate it with POST /auth/refresh; " +
                "presenting an already rotated token revokes the whole session. Never log this value.",
    )
    val refreshToken: String,
    @field:Schema(
        description =
            "Effective refresh deadline (UTC), the earlier of idle (default 7 days) and absolute expiry.",
        example = "2027-01-18T21:00:00Z",
    )
    val refreshTokenExpiresAt: String,
    @field:Schema(description = "Fixed session deadline in UTC (default 30 days from login).")
    val sessionExpiresAt: String,
    val user: PersistedAuthenticatedUserResponse,
) {
    override fun toString(): String = "PersistedLoginResponse(token=[REDACTED], refresh=[REDACTED], user=[REDACTED])"

    companion object {
        fun from(session: AuthenticatedSession): PersistedLoginResponse =
            PersistedLoginResponse(
                accessToken = session.token.accessToken,
                tokenType = "Bearer",
                expiresIn = session.token.expiresInSeconds,
                refreshToken = session.refreshToken.token,
                refreshTokenExpiresAt = session.session.refreshExpiresAt.toString(),
                sessionExpiresAt = session.session.absoluteExpiresAt.toString(),
                user = PersistedAuthenticatedUserResponse.from(session.user),
            )
    }
}

data class PersistedAuthenticatedUserResponse(
    val id: String,
    val name: String,
    val email: String,
    val roles: Set<String>,
) {
    override fun toString(): String = "PersistedAuthenticatedUserResponse([REDACTED])"

    companion object {
        fun from(user: User): PersistedAuthenticatedUserResponse =
            PersistedAuthenticatedUserResponse(
                id = user.id.toString(),
                name = user.name,
                email = user.email,
                roles = user.roles.map { it.name }.toSet(),
            )
    }
}
