package br.com.brunno.features.auth.api.dto

import br.com.brunno.features.auth.application.CurrentSession
import org.eclipse.microprofile.openapi.annotations.media.Schema

/** Identity restoration result for an authenticated session. */
data class SessionIdentityResponse(
    val user: PersistedAuthenticatedUserResponse,
    @field:Schema(description = "Session identifier; matches the sid claim of the access token.")
    val sessionId: String,
    @field:Schema(
        description = "Absolute session expiration (ISO-8601 UTC). Idle inactivity can end it earlier.",
        example = "2027-01-18T21:00:00Z",
    )
    val expiresAt: String,
) {
    override fun toString(): String = "SessionIdentityResponse(user=[REDACTED], sessionId=[REDACTED])"

    companion object {
        fun from(current: CurrentSession): SessionIdentityResponse =
            SessionIdentityResponse(
                user =
                    PersistedAuthenticatedUserResponse(
                        id = current.user.id.toString(),
                        name = current.user.name,
                        email = current.user.email,
                        roles =
                            current.user.roles
                                .map { it.name }
                                .toSet(),
                    ),
                sessionId = current.session.id.toString(),
                expiresAt = current.session.absoluteExpiresAt.toString(),
            )
    }
}
