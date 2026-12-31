package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.api.dto.WebSessionResponse
import br.com.brunno.features.auth.application.ClientRequestMetadata
import br.com.brunno.features.auth.application.LoginPersistedUserUseCase
import br.com.brunno.features.auth.application.LoginRateLimitAdmissionService
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.shared.http.RateLimit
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
import java.time.Clock

/**
 * Production-only Same-Origin Web SPA login (AQK-31, Model A1).
 * Channel enablement (`404`) and Same-Origin CSRF checks (`403`) run earlier
 * in [WebAuthOriginFilter] before JSON parsing and Bean Validation.
 */
@IfBuildProfile("prod")
@WebAuthGuarded
@Path("/auth/web")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Web Auth", description = "Same-Origin Web SPA authentication endpoints (HttpOnly refresh cookie)")
@APIResponse(responseCode = "403", description = "Origin, Sec-Fetch-Site or anti-CSRF header rejected")
@APIResponse(responseCode = "404", description = "Web authentication channel disabled")
@APIResponse(
    responseCode = "429",
    description = "Too many login attempts",
    headers = [Header(name = "Retry-After", required = true, schema = Schema(type = SchemaType.INTEGER))],
)
class WebAuthLoginResource(
    private val loginUseCase: LoginPersistedUserUseCase,
    private val admissionService: LoginRateLimitAdmissionService,
    private val webAuthPolicy: WebAuthPolicy,
    private val clock: Clock,
) {
    @POST
    @Path("/login")
    @RateLimit(maxRequests = LOGIN_RATE_LIMIT_MAX_REQUESTS, windowSeconds = RATE_LIMIT_WINDOW_SECONDS)
    @Operation(
        summary = "Web SPA login (HttpOnly refresh cookie)",
        description =
            "Authenticates persisted USER or ADMIN credentials on the conservative WEB channel. " +
                "Requires an allowed Origin header, Sec-Fetch-Site: same-origin (when sent), and " +
                "X-Client-Channel: web. The opaque refresh token is emitted exclusively in Set-Cookie.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Authenticated on WEB channel",
        content = [Content(schema = Schema(implementation = WebSessionResponse::class))],
    )
    @APIResponse(responseCode = "400", description = "Invalid login request")
    @APIResponse(responseCode = "401", description = "Invalid credentials")
    @APIResponse(responseCode = "500", description = "Login processing failed")
    fun login(
        @RequestBody(required = true) @Valid request: LoginRequest?,
        @Context httpRequest: HttpServerRequest,
    ): Response {
        if (request == null) throw BadRequestException()

        val verifiedIp = AuthApiErrors.verifiedClientIp(httpRequest)
        val client = ClientRequestMetadata(userAgent = httpRequest.getHeader("User-Agent"), ipAddress = verifiedIp)

        admissionService.reserve(request.email, verifiedIp)
        val authenticated =
            loginUseCase.executeForChannel(
                email = request.email,
                rawPassword = request.password,
                channelConfig = webAuthPolicy.toChannelConfig(),
                client = client,
            )
        return WebAuthResponses.sessionOk(authenticated, webAuthPolicy, clock.instant())
    }

    @ServerExceptionMapper
    fun webLoginError(failure: Exception): Response = AuthApiErrors.mapLoginFailure(failure, log, LOGIN_FAILED_LOG)

    private companion object {
        const val LOGIN_RATE_LIMIT_MAX_REQUESTS = 10
        const val RATE_LIMIT_WINDOW_SECONDS = 60
        const val LOGIN_FAILED_LOG = "Web login processing failed"
        val log: Logger = Logger.getLogger(WebAuthLoginResource::class.java)
    }
}
