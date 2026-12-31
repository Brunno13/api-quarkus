package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.ActiveSessionsResponse
import br.com.brunno.features.auth.api.dto.PersistedLoginResponse
import br.com.brunno.features.auth.api.dto.RefreshRequest
import br.com.brunno.features.auth.api.dto.SessionIdentityResponse
import br.com.brunno.features.auth.api.dto.SessionSummaryResponse
import br.com.brunno.features.auth.application.GetSessionUseCase
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.ListActiveSessionsUseCase
import br.com.brunno.features.auth.application.LogoutSessionUseCase
import br.com.brunno.features.auth.application.RefreshSessionUseCase
import br.com.brunno.features.auth.application.RevokeAllSessionsUseCase
import br.com.brunno.features.auth.application.RevokeSessionUseCase
import br.com.brunno.features.auth.application.SessionNotFoundException
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.InvalidSessionExceptionMapper
import br.com.brunno.shared.error.SessionNotFoundExceptionMapper
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.Authenticated
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.GET
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper

/**
 * Refresh session endpoints, active when persisted session storage is
 * enabled. The refresh endpoint authenticates with the opaque token in the
 * body; logout and identity confirmation authenticate with the access JWT
 * and identify the session through its `sid` claim.
 */
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
@Path("/auth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Auth", description = "Authentication endpoints")
class AuthSessionResource(
    private val refreshSessionUseCase: RefreshSessionUseCase,
    private val logoutSessionUseCase: LogoutSessionUseCase,
    private val getSessionUseCase: GetSessionUseCase,
    private val listActiveSessionsUseCase: ListActiveSessionsUseCase,
    private val revokeSessionUseCase: RevokeSessionUseCase,
    private val revokeAllSessionsUseCase: RevokeAllSessionsUseCase,
    private val identity: SecurityIdentity,
) {
    @POST
    @Path("/refresh")
    @Operation(
        summary = "Refresh session tokens",
        description =
            "Rotates a refresh session: the presented opaque token is consumed and a fresh access " +
                "token plus a new opaque refresh token are returned. Presenting an already rotated, " +
                "revoked or expired token returns a generic 401. Reuse revokes the active session. " +
                "Serialize exchanges and replace both credentials atomically. Sign in again after a lost " +
                "response or after 10,000 successful rotations. Session timestamps use UTC milliseconds. " +
                "Issued access tokens remain subject to expiry and verifier clock skew.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Session rotated",
        content = [Content(schema = Schema(implementation = PersistedLoginResponse::class))],
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid refresh request",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description = "Invalid, reused, revoked or expired refresh token",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Refresh processing failed. Discard local credentials and sign in again. Do not retry.",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun refresh(
        @RequestBody(required = true) @Valid request: RefreshRequest?,
        @Context httpRequest: HttpServerRequest,
    ): PersistedLoginResponse {
        if (request == null) throw BadRequestException()

        val userAgent = httpRequest.getHeader("User-Agent")
        val ipAddress = AuthApiErrors.optionalClientIp(httpRequest)
        return PersistedLoginResponse.from(
            refreshSessionUseCase.execute(request.refreshToken, userAgent, ipAddress),
        )
    }

    @POST
    @Path("/logout")
    @Authenticated
    @Operation(
        summary = "Log out of the current session",
        description =
            "Revokes the session identified by the access token sid claim. Idempotent: revoking an " +
                "already revoked session succeeds after confirming persistence. Once revoked, all other " +
                "protected endpoints immediately reject the session with 401 (SESSION_REVOKED) and " +
                "further refreshes fail with 401.",
    )
    @APIResponse(
        responseCode = "204",
        description = "Session revoked",
    )
    @APIResponse(
        responseCode = "401",
        description = "Missing or invalid access token. Authentication failures can have an empty body.",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "Session not found for the authenticated user",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Logout processing failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun logout(): Response {
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        logoutSessionUseCase.execute(userId, sessionId)
        return Response.noContent().build()
    }

    @GET
    @Path("/session")
    @Authenticated
    @Operation(
        summary = "Confirm the current session identity",
        description =
            "Restores the identity behind the access token: the session must exist, belong to the " +
                "authenticated user and still be active. Use after an app restart to confirm the " +
                "stored session. Legacy JWTs without sid require a new login (401).",
    )
    @APIResponse(
        responseCode = "200",
        description = "Active session identity",
        content = [Content(schema = Schema(implementation = SessionIdentityResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description =
            "Missing, invalid or revoked session access token (returns code=SESSION_REVOKED when the " +
                "persisted session is inactive or absent).",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "User account not found",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Session lookup failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun session(): SessionIdentityResponse {
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        return SessionIdentityResponse.from(getSessionUseCase.execute(userId, sessionId))
    }

    @GET
    @Path("/sessions")
    @Authenticated
    @Operation(
        summary = "List active sessions",
        description =
            "Lists active sessions belonging to the authenticated user, ordered by most recent " +
                "activity. Marks the caller's session with current=true. Requires the current session " +
                "to be active.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Active sessions",
        content = [Content(schema = Schema(implementation = ActiveSessionsResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description = "Missing, invalid or revoked session access token (code=SESSION_REVOKED)",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "Current session not found or inactive",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Session processing failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun listSessions(): ActiveSessionsResponse {
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        val active = listActiveSessionsUseCase.execute(userId, sessionId)
        return ActiveSessionsResponse(
            sessions = active.map { SessionSummaryResponse.from(it, sessionId) },
        )
    }

    @DELETE
    @Path("/sessions/{id}")
    @Authenticated
    @Operation(
        summary = "Revoke a session by ID",
        description =
            "Revokes a session owned by the authenticated user, including the caller's own session. " +
                "Idempotent for already-revoked sessions owned by the caller. Returns 404 for unknown " +
                "or third-party sessions.",
    )
    @APIResponse(responseCode = "204", description = "Session revoked")
    @APIResponse(
        responseCode = "400",
        description = "Invalid session ID format",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description = "Missing, invalid or revoked session access token (code=SESSION_REVOKED)",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "Session not found or owned by another user",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Session processing failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun revokeSession(
        @PathParam("id") rawId: String,
    ): Response {
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        val targetId =
            canonicalSessionUuid(rawId)
                ?: return AuthApiErrors.badRequest(MessageKeys.ERROR_SESSION_INVALID_ID)
        revokeSessionUseCase.execute(userId, sessionId, targetId)
        return Response.noContent().build()
    }

    @DELETE
    @Path("/sessions")
    @Authenticated
    @Operation(
        summary = "Revoke active sessions",
        description =
            "Revokes all other active sessions owned by the authenticated user while keeping the " +
                "current session active. Set includeCurrent=true to perform a global logout.",
    )
    @APIResponse(
        responseCode = "204",
        description = "Active sessions revoked",
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid includeCurrent query parameter",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description = "Authentication required or session revoked (code=SESSION_REVOKED)",
    )
    @APIResponse(
        responseCode = "404",
        description = "Caller session is inactive or absent",
    )
    @APIResponse(
        responseCode = "500",
        description = "Bulk revocation failed",
    )
    fun revokeAllSessions(
        @QueryParam("includeCurrent") rawIncludeCurrent: String?,
    ): Response {
        val includeCurrent =
            when (rawIncludeCurrent) {
                null, "false" -> false
                "true" -> true
                else -> return AuthApiErrors.badRequest(MessageKeys.ERROR_SESSION_INVALID_INCLUDE_CURRENT)
            }
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        revokeAllSessionsUseCase.execute(userId, sessionId, includeCurrent)
        return Response.noContent().build()
    }

    // Scoped to this resource. Never forward a parser, storage or token
    // exception to the logger. Missing or forbidden credentials are answered
    // with the standard status and no body; they are not session failures.
    @ServerExceptionMapper
    fun sessionError(failure: Exception): Response =
        when (failure) {
            is InvalidSessionException -> {
                sessionMapper.toResponse(failure)
            }

            is SessionNotFoundException -> {
                notFoundMapper.toResponse(failure)
            }

            is ConstraintViolationException, is MismatchedInputException -> {
                invalidRequest()
            }

            is UnauthorizedException -> {
                Response.status(Response.Status.UNAUTHORIZED).build()
            }

            is ForbiddenException -> {
                Response.status(Response.Status.FORBIDDEN).build()
            }

            is WebApplicationException -> {
                AuthApiErrors.httpError(failure, ::invalidRequest, ::failedProcessing)
            }

            else -> {
                failedProcessing()
            }
        }

    private fun invalidRequest(): Response = AuthApiErrors.badRequest(MessageKeys.ERROR_AUTH_INVALID_REFRESH_REQUEST)

    private fun failedProcessing(): Response {
        log.error("Session processing failed")
        return AuthApiErrors.errorResponse(
            Response.Status.INTERNAL_SERVER_ERROR,
            MessageKeys.ERROR_SESSION_PROCESSING_FAILED,
        )
    }

    private companion object {
        val log: Logger = Logger.getLogger(AuthSessionResource::class.java)
        val sessionMapper = InvalidSessionExceptionMapper()
        val notFoundMapper = SessionNotFoundExceptionMapper()
    }
}
