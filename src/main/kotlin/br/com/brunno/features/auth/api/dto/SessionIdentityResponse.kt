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
    @field:Schema(
        description = "Client channel bound to this session.",
        enumeration = ["MOBILE", "WEB"],
    )
    val channel: String,
    @field:Schema(
        description = "Sliding inactivity timeout configured for this session channel in seconds.",
        minimum = "60",
    )
    val idleTimeoutSeconds: Long,
    @field:Schema(
        description =
            "Next effective inactivity/session deadline (ISO-8601 UTC), the earlier of idle and absolute expiry.",
        example = "2027-01-18T21:00:00Z",
    )
    val idleExpiresAt: String,
) {
    override fun toString(): String = "SessionIdentityResponse(user=[REDACTED], sessionId=[REDACTED])"

    companion object {
        fun from(current: CurrentSession): SessionIdentityResponse =
            SessionIdentityResponse(
                user = PersistedAuthenticatedUserResponse.from(current.user),
                sessionId = current.session.id.toString(),
                expiresAt = current.session.absoluteExpiresAt.toString(),
                channel = current.session.channel.name,
                idleTimeoutSeconds = current.idleTimeoutSeconds,
                idleExpiresAt = current.session.refreshExpiresAt.toString(),
            )
    }
}
