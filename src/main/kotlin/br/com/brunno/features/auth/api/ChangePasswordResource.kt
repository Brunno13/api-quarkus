package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.ChangePasswordRequest
import br.com.brunno.features.auth.application.ChangePasswordUseCase
import br.com.brunno.features.auth.application.InvalidCredentialsException
import br.com.brunno.features.auth.application.InvalidInitialPasswordException
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.LoginRateLimitExceededException
import br.com.brunno.features.auth.application.SessionNotFoundException
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.InvalidCredentialsExceptionMapper
import br.com.brunno.shared.error.InvalidSessionExceptionMapper
import br.com.brunno.shared.error.LoginRateLimitExceededExceptionMapper
import br.com.brunno.shared.error.SessionNotFoundExceptionMapper
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.arc.profile.IfBuildProfile
import io.quarkus.security.Authenticated
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType
import org.eclipse.microprofile.openapi.annotations.headers.Header
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper

/** Production-only authenticated password change endpoint (AQK-13). */
@IfBuildProfile("prod")
@Path("/auth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Auth", description = "Authentication endpoints")
class ChangePasswordResource(
    private val changePasswordUseCase: ChangePasswordUseCase,
    private val identity: SecurityIdentity,
) {
    @PUT
    @Path("/password")
    @Authenticated
    @Operation(
        summary = "Change the authenticated user's password",
        description =
            "Verifies the current password (rate-limited before BCrypt), validates the new password " +
                "policy (15+ Unicode code points, max 72 UTF-8 bytes, different from current), updates " +
                "the credential hash, and revokes all other active sessions while preserving the " +
                "current session.",
    )
    @APIResponse(responseCode = "204", description = "Password updated and other sessions revoked")
    @APIResponse(
        responseCode = "400",
        description = "Invalid password change request or policy violation",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description =
            "Invalid current password, missing/invalid access token or revoked session (code=SESSION_REVOKED)",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "User or credential not found",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "429",
        description = "Rate limit exceeded",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        headers = [
            Header(
                name = "Retry-After",
                required = true,
                schema = Schema(type = SchemaType.INTEGER, minimum = "1"),
                description = "Retry wait in seconds",
            ),
        ],
    )
    @APIResponse(
        responseCode = "500",
        description = "Password change failed",
    )
    fun changePassword(
        @RequestBody(required = true) @Valid request: ChangePasswordRequest?,
        @Context httpRequest: HttpServerRequest,
    ): Response {
        if (request == null) throw BadRequestException()
        val (userId, sessionId) = AuthApiErrors.authenticatedSessionIds(identity)
        val verifiedIp = AuthApiErrors.verifiedClientIp(httpRequest)
        changePasswordUseCase.execute(
            userId = userId,
            currentSessionId = sessionId,
            currentPassword = request.currentPassword,
            newPassword = request.newPassword,
            verifiedClientIp = verifiedIp,
        )
        return Response.noContent().build()
    }

    @ServerExceptionMapper
    fun passwordError(failure: Exception): Response =
        when (failure) {
            is InvalidCredentialsException -> credentialsMapper.toResponse(failure)
            is InvalidInitialPasswordException -> AuthApiErrors.badRequest(MessageKeys.ERROR_AUTH_INVALID_PASSWORD)
            is LoginRateLimitExceededException -> rateLimitMapper.toResponse(failure)
            is InvalidSessionException -> sessionMapper.toResponse(failure)
            is SessionNotFoundException -> notFoundMapper.toResponse(failure)
            is ConstraintViolationException, is MismatchedInputException -> invalidRequest()
            is UnauthorizedException -> Response.status(Response.Status.UNAUTHORIZED).build()
            is ForbiddenException -> Response.status(Response.Status.FORBIDDEN).build()
            is WebApplicationException -> AuthApiErrors.httpError(failure, ::invalidRequest, ::failedChange)
            else -> failedChange()
        }

    private fun invalidRequest(): Response =
        AuthApiErrors.badRequest(
            MessageKeys.ERROR_AUTH_INVALID_PASSWORD_CHANGE_REQUEST,
        )

    private fun failedChange(): Response {
        log.error("Password change failed")
        return AuthApiErrors.errorResponse(
            Response.Status.INTERNAL_SERVER_ERROR,
            MessageKeys.ERROR_AUTH_PASSWORD_CHANGE_FAILED,
        )
    }

    private companion object {
        val log: Logger = Logger.getLogger(ChangePasswordResource::class.java)
        val credentialsMapper = InvalidCredentialsExceptionMapper()
        val rateLimitMapper = LoginRateLimitExceededExceptionMapper()
        val sessionMapper = InvalidSessionExceptionMapper()
        val notFoundMapper = SessionNotFoundExceptionMapper()
    }
}
