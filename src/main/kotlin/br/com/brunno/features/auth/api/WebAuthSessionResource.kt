package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.WebSessionResponse
import br.com.brunno.features.auth.application.ClientRequestMetadata
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.LogoutWebSessionUseCase
import br.com.brunno.features.auth.application.RefreshSessionUseCase
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.shared.http.RateLimit
import br.com.brunno.shared.i18n.MessageKeys
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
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
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.time.Clock

/**
 * Same-Origin Web SPA refresh and logout endpoints (AQK-31, Model A1).
 * Channel enablement (`404`) and Same-Origin CSRF checks (`403`) run earlier
 * in [WebAuthOriginFilter]. Reads the opaque refresh token exclusively from
 * the HttpOnly cookie, enforces strict `WEB` channel isolation, and clears
 * the cookie on logout or `401`.
 */
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
@WebAuthGuarded
@Path("/auth/web")
@Consumes(MediaType.WILDCARD)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Web Auth", description = "Same-Origin Web SPA authentication endpoints (HttpOnly refresh cookie)")
@APIResponse(responseCode = "401", description = "Invalid, expired, revoked or cross-channel session (clears cookie)")
@APIResponse(responseCode = "403", description = "Origin, Sec-Fetch-Site or anti-CSRF header rejected")
@APIResponse(responseCode = "404", description = "Web authentication channel disabled")
@APIResponse(
    responseCode = "429",
    description = "Too many web session requests",
    headers = [Header(name = "Retry-After", required = true, schema = Schema(type = SchemaType.INTEGER))],
)
@APIResponse(responseCode = "500", description = "Web session processing failed")
class WebAuthSessionResource(
    private val refreshSessionUseCase: RefreshSessionUseCase,
    private val logoutWebSessionUseCase: LogoutWebSessionUseCase,
    private val webAuthPolicy: WebAuthPolicy,
    private val identity: SecurityIdentity,
    private val clock: Clock,
) {
    @POST
    @Path("/refresh")
    @RateLimit(maxRequests = SESSION_RATE_LIMIT_MAX_REQUESTS, windowSeconds = RATE_LIMIT_WINDOW_SECONDS)
    @Operation(
        summary = "Refresh WEB session via HttpOnly cookie",
        description =
            "Rotates the WEB refresh token read exclusively from the HttpOnly cookie. Requires an " +
                "allowed Origin header, Sec-Fetch-Site: same-origin (when sent), and X-Client-Channel: web.",
    )
    @APIResponse(
        responseCode = "200",
        description = "WEB session rotated",
        content = [Content(schema = Schema(implementation = WebSessionResponse::class))],
    )
    fun refresh(
        @Context httpRequest: HttpServerRequest,
    ): Response {
        val cookieHeaders = httpRequest.headers()?.getAll(WebRefreshCookieCodec.COOKIE_HEADER).orEmpty()
        val cookie =
            when (val lookup = WebRefreshCookieCodec.extract(cookieHeaders, webAuthPolicy)) {
                is RefreshCookieLookup.Valid -> {
                    lookup.token
                }

                RefreshCookieLookup.Missing, RefreshCookieLookup.InvalidOrDuplicate -> {
                    throw InvalidSessionException("Invalid refresh token")
                }
            }
        val client =
            ClientRequestMetadata(
                userAgent = httpRequest.getHeader("User-Agent"),
                ipAddress = AuthApiErrors.optionalClientIp(httpRequest),
            )
        val rotated =
            refreshSessionUseCase.executeForChannel(
                rawToken = cookie,
                channelConfig = webAuthPolicy.toChannelConfig(),
                client = client,
            )
        return WebAuthResponses.sessionOk(rotated, webAuthPolicy, clock.instant())
    }

    @POST
    @Path("/logout")
    @RateLimit(maxRequests = SESSION_RATE_LIMIT_MAX_REQUESTS, windowSeconds = RATE_LIMIT_WINDOW_SECONDS)
    @Operation(
        summary = "Log out of the current WEB session",
        description =
            "Revokes the WEB session identified by a valid Bearer token and/or the HttpOnly refresh cookie. " +
                "When the in-memory access JWT is expired or absent, omit Authorization so logout completes via " +
                "cookie only. Idempotent and always clears the refresh cookie (Max-Age=0). Rejects MOBILE " +
                "sessions with 401.",
    )
    @APIResponse(responseCode = "204", description = "WEB session revoked and cookie cleared")
    fun logout(
        @Context httpRequest: HttpServerRequest,
    ): Response {
        val cookieHeaders = httpRequest.headers()?.getAll(WebRefreshCookieCodec.COOKIE_HEADER).orEmpty()
        val cookieToken =
            when (val lookup = WebRefreshCookieCodec.extract(cookieHeaders, webAuthPolicy)) {
                is RefreshCookieLookup.Valid -> {
                    lookup.token
                }

                RefreshCookieLookup.Missing -> {
                    null
                }

                RefreshCookieLookup.InvalidOrDuplicate -> {
                    throw InvalidSessionException()
                }
            }
        val bearerIds =
            if (identity.isAnonymous) {
                null
            } else {
                AuthApiErrors.authenticatedSessionIds(identity)
            }
        logoutWebSessionUseCase.execute(bearerIds, cookieToken)
        return WebAuthResponses.clearedNoContent(webAuthPolicy)
    }

    @ServerExceptionMapper
    fun webSessionError(failure: Exception): Response =
        when (failure) {
            is InvalidSessionException -> {
                WebAuthResponses.clearedUnauthorized(
                    MessageKeys.sessionReasonKey(failure.reason),
                    webAuthPolicy,
                )
            }

            is WebApplicationException -> {
                AuthApiErrors.httpError(
                    failure,
                    { AuthApiErrors.badRequest(MessageKeys.ERROR_AUTH_INVALID_REFRESH_REQUEST) },
                    ::failedProcessing,
                )
            }

            else -> {
                failedProcessing()
            }
        }

    private fun failedProcessing(): Response {
        log.error("Web session processing failed")
        return AuthApiErrors.errorResponse(
            Response.Status.INTERNAL_SERVER_ERROR,
            MessageKeys.ERROR_SESSION_PROCESSING_FAILED,
        )
    }

    private companion object {
        const val SESSION_RATE_LIMIT_MAX_REQUESTS = 20
        const val RATE_LIMIT_WINDOW_SECONDS = 60
        val log: Logger = Logger.getLogger(WebAuthSessionResource::class.java)
    }
}
