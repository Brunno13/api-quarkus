package br.com.brunno.features.auth.api.dto

import br.com.brunno.features.auth.application.AuthenticatedSession
import org.eclipse.microprofile.openapi.annotations.media.Schema

/**
 * Web SPA session response (AQK-31). The opaque refresh token is never
 * included in this JSON body; it is delivered exclusively via an HttpOnly
 * refresh cookie on `/auth/web/login` and `/auth/web/refresh`.
 */
data class WebSessionResponse(
    @field:Schema(description = "Short-lived RS256 access JWT held in memory only. Never log or persist.")
    val accessToken: String,
    @field:Schema(enumeration = ["Bearer"])
    val tokenType: String,
    @field:Schema(
        description = "Access token lifetime in seconds from issuance.",
        minimum = "60",
        maximum = "900",
    )
    val expiresIn: Long,
    @field:Schema(enumeration = ["WEB"])
    val channel: String,
    @field:Schema(
        description = "Sliding inactivity timeout configured for the WEB channel in seconds.",
        minimum = "60",
    )
    val idleTimeoutSeconds: Long,
    @field:Schema(
        description =
            "Next effective inactivity/session deadline (ISO-8601 UTC), the earlier of idle and absolute expiry.",
        example = "2027-01-18T21:30:00Z",
    )
    val idleExpiresAt: String,
    @field:Schema(description = "Fixed absolute WEB session deadline in ISO-8601 UTC.")
    val sessionExpiresAt: String,
    val user: PersistedAuthenticatedUserResponse,
) {
    override fun toString(): String = "WebSessionResponse(token=[REDACTED], user=[REDACTED])"

    companion object {
        fun from(
            session: AuthenticatedSession,
            idleTimeoutSeconds: Long,
        ): WebSessionResponse =
            WebSessionResponse(
                accessToken = session.token.accessToken,
                tokenType = "Bearer",
                expiresIn = session.token.expiresInSeconds,
                channel = session.session.channel.name,
                idleTimeoutSeconds = idleTimeoutSeconds,
                idleExpiresAt = session.session.refreshExpiresAt.toString(),
                sessionExpiresAt = session.session.absoluteExpiresAt.toString(),
                user = PersistedAuthenticatedUserResponse.from(session.user),
            )
    }
}
