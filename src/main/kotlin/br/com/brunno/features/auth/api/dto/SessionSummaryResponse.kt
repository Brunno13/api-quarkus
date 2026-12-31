package br.com.brunno.features.auth.api.dto

import br.com.brunno.features.auth.domain.AuthSession
import org.eclipse.microprofile.openapi.annotations.media.Schema
import java.util.UUID

@Schema(description = "Summary of an active refresh session owned by the authenticated user")
data class SessionSummaryResponse(
    @field:Schema(description = "Canonical UUID of the session")
    val id: String,
    @field:Schema(description = "True when this session matches the caller's access token sid claim")
    val current: Boolean,
    @field:Schema(description = "Sanitized User-Agent recorded for the session, or null when unavailable")
    val userAgent: String?,
    @field:Schema(description = "Verified origin IP address recorded for the session, or null when unavailable")
    val ipAddress: String?,
    @field:Schema(description = "Session creation timestamp in UTC milliseconds (ISO-8601)")
    val createdAt: String,
    @field:Schema(description = "Last activity timestamp in UTC milliseconds (ISO-8601)")
    val lastUsedAt: String,
    @field:Schema(description = "Absolute session expiration timestamp in UTC milliseconds (ISO-8601)")
    val expiresAt: String,
    @field:Schema(description = "Client channel bound to this session", enumeration = ["MOBILE", "WEB"])
    val channel: String,
) {
    companion object {
        fun from(
            session: AuthSession,
            currentSessionId: UUID,
        ): SessionSummaryResponse =
            SessionSummaryResponse(
                id = session.id.toString(),
                current = session.id == currentSessionId,
                userAgent = session.userAgent,
                ipAddress = session.ipAddress,
                createdAt = session.createdAt.toString(),
                lastUsedAt = session.lastUsedAt.toString(),
                expiresAt = session.absoluteExpiresAt.toString(),
                channel = session.channel.name,
            )
    }
}
