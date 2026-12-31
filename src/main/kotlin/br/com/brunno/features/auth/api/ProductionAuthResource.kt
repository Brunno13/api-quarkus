package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.api.dto.PersistedLoginResponse
import br.com.brunno.features.auth.application.LoginPersistedUserUseCase
import br.com.brunno.features.auth.application.LoginRateLimitAdmissionService
import br.com.brunno.shared.error.ApiErrorResponse
import io.quarkus.arc.profile.IfBuildProfile
import io.vertx.core.http.HttpServerRequest
import jakarta.validation.Valid
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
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
            "Authenticates persisted credentials and opens a refresh session. Returns a fixed-lifetime " +
                "RS256 Bearer access token and an opaque refresh token stored server-side as a hash. " +
                "Rotate the session with POST /auth/refresh; a new login does not revoke earlier " +
                "sessions. No session cookie is issued.",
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

        val verifiedIp = AuthApiErrors.verifiedClientIp(httpRequest)
        val userAgent = httpRequest.getHeader("User-Agent")

        // Reserve before BCrypt and before signing a token. A failed store or
        // missing peer address must not fall back to an unprotected login.
        admissionService.reserve(request.email, verifiedIp)
        return PersistedLoginResponse.from(
            loginUseCase.execute(request.email, request.password, userAgent, verifiedIp),
        )
    }

    // Scoped to this resource. Never forward a parser, storage or signing exception to the logger.
    @ServerExceptionMapper
    fun loginError(failure: Exception): Response = AuthApiErrors.mapLoginFailure(failure, log, LOGIN_FAILED_LOG)

    private companion object {
        const val LOGIN_FAILED_LOG = "Login processing failed"
        val log: Logger = Logger.getLogger(ProductionAuthResource::class.java)
    }
}
