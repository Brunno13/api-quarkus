package br.com.brunno.features.auth.api.dto

import br.com.brunno.features.auth.application.AuthenticatedSession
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
    val user: PersistedAuthenticatedUserResponse,
) {
    override fun toString(): String = "PersistedLoginResponse(accessToken=[REDACTED], user=[REDACTED])"

    companion object {
        fun from(session: AuthenticatedSession): PersistedLoginResponse =
            PersistedLoginResponse(
                accessToken = session.token.accessToken,
                tokenType = "Bearer",
                expiresIn = session.token.expiresInSeconds,
                user =
                    PersistedAuthenticatedUserResponse(
                        id = session.user.id.toString(),
                        name = session.user.name,
                        email = session.user.email,
                        roles =
                            session.user.roles
                                .map { it.name }
                                .toSet(),
                    ),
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
}
