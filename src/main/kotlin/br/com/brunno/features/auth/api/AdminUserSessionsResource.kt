package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.ActiveSessionsResponse
import br.com.brunno.features.auth.api.dto.SessionSummaryResponse
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.shared.error.HttpStatusErrorSupport
import br.com.brunno.shared.error.InvalidSessionExceptionMapper
import br.com.brunno.shared.i18n.MessageKeys
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.identity.SecurityIdentity
import jakarta.annotation.security.RolesAllowed
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.time.Clock
import java.util.UUID

/**
 * Administrative audit and revocation endpoints for third-party user sessions (AQK-32).
 * Every mutation emits structured audit logs containing `actorId` and `targetUserId`
 * without ever exposing tokens or hashes.
 */
@IfBuildProperty(name = "app.auth.sessions.enabled", stringValue = "true")
@Path("/admin/users/{userId}/sessions")
@RolesAllowed("ADMIN")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Admin Sessions", description = "ADMIN endpoints for auditing and revoking user sessions")
@APIResponse(responseCode = "400", description = "Invalid user or session ID")
@APIResponse(responseCode = "401", description = "Missing or revoked admin session")
@APIResponse(responseCode = "403", description = "ADMIN role required")
@APIResponse(responseCode = "404", description = "User or session not found")
class AdminUserSessionsResource(
    private val sessions: AuthSessionRepository,
    private val users: UserRepository,
    private val identity: SecurityIdentity,
    private val clock: Clock,
) {
    @GET
    @Operation(summary = "List active sessions of a target user")
    fun listSessions(
        @PathParam("userId") rawUserId: String,
    ): Response =
        withTargetUser(rawUserId) { actorId, actorSessionId, userId ->
            val active = sessions.findActiveByUserId(userId, clock.instant())
            log.infof(
                "Admin listed user sessions (actorId=%s, targetUserId=%s, count=%d)",
                actorId,
                userId,
                active.size,
            )
            Response
                .ok(
                    ActiveSessionsResponse(
                        sessions = active.map { SessionSummaryResponse.from(it, actorSessionId) },
                    ),
                ).build()
        }

    @DELETE
    @Path("/{sessionId}")
    @Operation(summary = "Revoke a specific session owned by a target user (idempotent)")
    @APIResponse(responseCode = "204", description = "Session revoked")
    fun revokeSession(
        @PathParam("userId") rawUserId: String,
        @PathParam("sessionId") rawSessionId: String,
    ): Response =
        withTargetUser(rawUserId) { actorId, _, userId ->
            val sessionId = canonicalSessionUuid(rawSessionId)
            val existing = sessionId?.let(sessions::findById)
            when {
                sessionId == null -> {
                    AuthApiErrors.badRequest(MessageKeys.ERROR_SESSION_INVALID_ID)
                }

                existing == null || existing.userId != userId -> {
                    AuthApiErrors.errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_SESSION_NOT_FOUND)
                }

                else -> {
                    val revoked = sessions.revokeIfActive(sessionId, clock.instant())
                    log.infof(
                        "Admin revoked user session (actorId=%s, targetUserId=%s, sessionId=%s, transitioned=%s)",
                        actorId,
                        userId,
                        sessionId,
                        revoked,
                    )
                    Response.noContent().build()
                }
            }
        }

    @DELETE
    @Operation(summary = "Revoke all active sessions owned by a target user")
    @APIResponse(responseCode = "204", description = "All target sessions revoked")
    fun revokeAllSessions(
        @PathParam("userId") rawUserId: String,
    ): Response =
        withTargetUser(rawUserId) { actorId, _, userId ->
            val revokedCount = sessions.revokeActiveByUserId(userId, excludeSessionId = null, now = clock.instant())
            log.infof(
                "Admin revoked all user sessions (actorId=%s, targetUserId=%s, revoked=%d)",
                actorId,
                userId,
                revokedCount,
            )
            Response.noContent().build()
        }

    private fun withTargetUser(
        rawUserId: String,
        action: (actorId: UUID, actorSessionId: UUID, targetUserId: UUID) -> Response,
    ): Response {
        val (actorId, actorSessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        val userId = canonicalSessionUuid(rawUserId)
        return when {
            userId == null -> {
                AuthApiErrors.badRequest(MessageKeys.ERROR_USER_INVALID_REQUEST)
            }

            users.findById(userId) == null -> {
                AuthApiErrors.errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_USER_NOT_FOUND)
            }

            else -> {
                action(actorId, actorSessionId, userId)
            }
        }
    }

    @ServerExceptionMapper
    fun sessionError(failure: Exception): Response =
        when (failure) {
            is InvalidSessionException -> {
                invalidSessionMapper.toResponse(failure)
            }

            else -> {
                HttpStatusErrorSupport.mapFrameworkError(
                    failure = failure,
                    badRequestKey = MessageKeys.ERROR_USER_INVALID_REQUEST,
                    notFoundKey = MessageKeys.ERROR_SESSION_NOT_FOUND,
                    fallback = {
                        log.errorf("Admin session operation failed (exception=%s)", failure.javaClass.simpleName)
                        AuthApiErrors.errorResponse(
                            Response.Status.INTERNAL_SERVER_ERROR,
                            MessageKeys.ERROR_SESSION_PROCESSING_FAILED,
                        )
                    },
                )
            }
        }

    private companion object {
        val invalidSessionMapper = InvalidSessionExceptionMapper()
        val log: Logger = Logger.getLogger(AdminUserSessionsResource::class.java)
    }
}
