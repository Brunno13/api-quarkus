package br.com.brunno.features.auth.api.dto

import org.eclipse.microprofile.openapi.annotations.media.Schema

@Schema(description = "List of active sessions belonging to the authenticated user")
data class ActiveSessionsResponse(
    @field:Schema(description = "Active sessions ordered by most recent activity")
    val sessions: List<SessionSummaryResponse>,
)
