package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.WebSessionResponse
import br.com.brunno.features.auth.application.AuthenticatedSession
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.shared.error.ApiErrorResponse
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.time.Duration
import java.time.Instant

/**
 * Response builders for the web auth endpoints (AQK-31).
 * `Cache-Control: no-store` and `Pragma: no-cache` are applied centrally by
 * `quarkus.http.filter.web-auth-no-store` to avoid duplicate headers.
 */
internal object WebAuthResponses {
    fun sessionOk(
        authenticated: AuthenticatedSession,
        policy: WebAuthPolicy,
        now: Instant,
    ): Response {
        val maxAgeSeconds = Duration.between(now, authenticated.session.refreshExpiresAt).seconds.coerceAtLeast(0L)
        val setCookie = WebRefreshCookieCodec.formatSetCookie(authenticated.refreshToken.token, maxAgeSeconds, policy)
        return Response
            .ok(WebSessionResponse.from(authenticated, policy.sessionPolicy.idleTtlSeconds))
            .type(MediaType.APPLICATION_JSON_TYPE)
            .header(WebRefreshCookieCodec.SET_COOKIE_HEADER, setCookie)
            .build()
    }

    fun clearedNoContent(policy: WebAuthPolicy): Response =
        Response
            .noContent()
            .header(WebRefreshCookieCodec.SET_COOKIE_HEADER, WebRefreshCookieCodec.formatClearCookie(policy))
            .build()

    fun clearedUnauthorized(
        detailKey: String,
        policy: WebAuthPolicy,
    ): Response =
        Response
            .status(Response.Status.UNAUTHORIZED)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .header(WebRefreshCookieCodec.SET_COOKIE_HEADER, WebRefreshCookieCodec.formatClearCookie(policy))
            .entity(
                ApiErrorResponse.localized(
                    Response.Status.UNAUTHORIZED.reasonPhrase,
                    Response.Status.UNAUTHORIZED.statusCode,
                    detailKey,
                ),
            ).build()
}
