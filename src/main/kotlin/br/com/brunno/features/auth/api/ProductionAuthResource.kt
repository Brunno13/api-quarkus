package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.api.dto.PersistedLoginResponse
import br.com.brunno.features.auth.application.InvalidCredentialsException
import br.com.brunno.features.auth.application.LoginPersistedUserUseCase
import br.com.brunno.features.auth.application.LoginRateLimitAdmissionService
import br.com.brunno.features.auth.application.LoginRateLimitExceededException
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.InvalidCredentialsExceptionMapper
import br.com.brunno.shared.error.LoginRateLimitExceededExceptionMapper
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.arc.profile.IfBuildProfile
import io.vertx.core.http.HttpServerRequest
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.POST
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

/** Production-only login. The existing dev/test mock remains independent. */
@IfBuildProfile("prod")
@Path("/auth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Auth", description = "Authentication endpoints")
class ProductionAuthResource(
    private val loginUseCase: LoginPersistedUserUseCase,
    private val admissionService: LoginRateLimitAdmissionService,
) {
    @POST
    @Path("/login")
    @Operation(
        summary = "Login",
        description =
            "Issues a fixed-lifetime RS256 Bearer access token. Sign in again to obtain a new token. " +
                "A new login does not revoke earlier tokens. No refresh token or session cookie is issued.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Authenticated",
        content = [Content(schema = Schema(implementation = PersistedLoginResponse::class))],
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid login request",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "401",
        description = "Invalid credentials",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "429",
        description = "Too many login attempts",
        headers = [
            Header(
                name = "Retry-After",
                description = "Seconds remaining in the rate-limit window",
                required = true,
                schema = Schema(type = SchemaType.INTEGER, minimum = "1"),
            ),
        ],
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "500",
        description = "Login processing failed",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun login(
        @RequestBody(required = true) @Valid request: LoginRequest?,
        @Context httpRequest: HttpServerRequest,
    ): PersistedLoginResponse {
        if (request == null) throw BadRequestException()

        // Quarkus uses the direct network peer unless the deployment explicitly
        // enables and restricts reverse-proxy forwarding. Never parse request
        // headers (Forwarded/X-Forwarded-For) in this resource.
        val verifiedIp =
            httpRequest
                .remoteAddress()
                ?.hostAddress()
                ?.takeIf { it.isNotBlank() && it.length <= 64 }
                ?: throw IllegalStateException("Login client address is unavailable")

        // Reserve before BCrypt and before signing a token. A failed store or
        // missing peer address must not fall back to an unprotected login.
        admissionService.reserve(request.email, verifiedIp)
        return PersistedLoginResponse.from(
            loginUseCase.execute(request.email, request.password),
        )
    }

    // Scoped to this resource. Never forward a parser, storage or signing exception to the logger.
    @ServerExceptionMapper
    fun loginError(failure: Exception): Response =
        when (failure) {
            is InvalidCredentialsException -> credentialsMapper.toResponse(failure)
            is LoginRateLimitExceededException -> rateLimitMapper.toResponse(failure)
            is ConstraintViolationException, is MismatchedInputException -> invalidRequest()
            is WebApplicationException -> httpError(failure)
            else -> failedLogin()
        }

    // The Quarkus JSON reader also wraps malformed input in a plain WebApplicationException.
    private fun httpError(failure: WebApplicationException): Response =
        when (failure.response.status) {
            Response.Status.BAD_REQUEST.statusCode -> {
                invalidRequest()
            }

            Response.Status.NOT_ACCEPTABLE.statusCode -> {
                errorResponse(Response.Status.NOT_ACCEPTABLE, "Requested response media type is not supported")
            }

            Response.Status.UNSUPPORTED_MEDIA_TYPE.statusCode -> {
                errorResponse(Response.Status.UNSUPPORTED_MEDIA_TYPE, "Request media type is not supported")
            }

            else -> {
                failedLogin()
            }
        }

    private fun invalidRequest(): Response = errorResponse(Response.Status.BAD_REQUEST, "Invalid login request")

    private fun failedLogin(): Response {
        log.error("Login processing failed")
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, "Login processing failed")
    }

    private fun errorResponse(
        status: Response.Status,
        detail: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse(status.reasonPhrase, status.statusCode, detail))
            .build()

    private companion object {
        val log: Logger = Logger.getLogger(ProductionAuthResource::class.java)
        val credentialsMapper = InvalidCredentialsExceptionMapper()
        val rateLimitMapper = LoginRateLimitExceededExceptionMapper()
    }
}
