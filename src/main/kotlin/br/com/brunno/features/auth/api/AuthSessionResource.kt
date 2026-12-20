package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.PersistedLoginResponse
import br.com.brunno.features.auth.api.dto.RefreshRequest
import br.com.brunno.features.auth.api.dto.SessionIdentityResponse
import br.com.brunno.features.auth.application.GetSessionUseCase
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.LogoutSessionUseCase
import br.com.brunno.features.auth.application.RefreshSessionUseCase
import br.com.brunno.features.auth.application.SessionNotFoundException
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.InvalidSessionExceptionMapper
import br.com.brunno.shared.error.SessionNotFoundExceptionMapper
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.Authenticated
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.GET
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.jwt.JsonWebToken
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.util.UUID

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
    ): PersistedLoginResponse {
        if (request == null) throw BadRequestException()

        return PersistedLoginResponse.from(refreshSessionUseCase.execute(request.refreshToken))
    }

    @POST
    @Path("/logout")
    @Authenticated
    @Operation(
        summary = "Log out of the current session",
        description =
            "Revokes the session identified by the access token sid claim. Idempotent: revoking an " +
                "already revoked session succeeds. Access tokens already issued keep their remaining " +
                "validity subject to verifier clock skew. Further refreshes are rejected.",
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
        val (userId, sessionId) = authenticatedSessionIds()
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
        description = "Missing or invalid access token. Authentication failures can have an empty body.",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "Session not found, inactive, or owned by another user",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Session lookup failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun session(): SessionIdentityResponse {
        val (userId, sessionId) = authenticatedSessionIds()
        return SessionIdentityResponse.from(getSessionUseCase.execute(userId, sessionId))
    }

    // Reads sub and sid from the verified JWT principal. Missing or malformed
    // values are rejected with the generic session failure.
    private fun authenticatedSessionIds(): Pair<UUID, UUID> {
        val principal =
            identity.principal as? JsonWebToken
                ?: throw InvalidSessionException(INVALID_TOKEN_REASON)

        val subject = principal.subject?.let(::canonicalSessionUuid)
        val sidClaim = principal.getClaim<Any?>(SID_CLAIM)
        val sessionId = (sidClaim as? String)?.let(::canonicalSessionUuid)

        if (subject == null || sessionId == null) {
            throw InvalidSessionException(INVALID_TOKEN_REASON)
        }
        return subject to sessionId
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

    private fun invalidRequest(): Response = AuthApiErrors.badRequest("Invalid refresh request")

    private fun failedProcessing(): Response {
        log.error("Session processing failed")
        return AuthApiErrors.errorResponse(Response.Status.INTERNAL_SERVER_ERROR, "Session processing failed")
    }

    private companion object {
        const val SID_CLAIM = "sid"
        const val INVALID_TOKEN_REASON = "Invalid session token"

        val log: Logger = Logger.getLogger(AuthSessionResource::class.java)
        val sessionMapper = InvalidSessionExceptionMapper()
        val notFoundMapper = SessionNotFoundExceptionMapper()
    }
}
