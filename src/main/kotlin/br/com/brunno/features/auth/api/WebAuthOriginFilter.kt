package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.shared.i18n.MessageKeys
import io.vertx.core.http.HttpServerRequest
import jakarta.annotation.Priority
import jakarta.ws.rs.NameBinding
import jakarta.ws.rs.Priorities
import jakarta.ws.rs.container.ContainerRequestContext
import jakarta.ws.rs.container.ContainerRequestFilter
import jakarta.ws.rs.container.PreMatching
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.Provider

/**
 * Post-matching binding ensuring no routing or path-normalization edge case can
 * ever invoke a web auth resource without passing [WebAuthOriginFilter]'s
 * enablement and Same-Origin CSRF checks (defense in depth for CWE-863).
 */
@NameBinding
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WebAuthGuarded

/**
 * Edge filter guarding the Same-Origin Web SPA authentication endpoints
 * (AQK-31, Model A1).
 *
 * Runs at `@PreMatching` after global HTTP rate limiting and locale
 * negotiation, and strictly before media-type matching (`415`), JSON parsing
 * and Bean Validation (`400`), so disabled channels uniformly return `404` and
 * CSRF violations uniformly return localized `403` without touching payloads.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION + WEB_AUTH_FILTER_PRIORITY_OFFSET)
class WebAuthOriginFilter(
    private val webAuthPolicy: WebAuthPolicy,
) : ContainerRequestFilter {
    @Context
    lateinit var httpRequest: HttpServerRequest

    override fun filter(requestContext: ContainerRequestContext) {
        val path = normalizedPath(requestContext.uriInfo.path)
        val method = requestContext.method.uppercase()
        if (isWebAuthPath(path) && method != "OPTIONS") {
            val rejection = evaluateGuard(method, httpRequest, webAuthPolicy)
            if (rejection != null) {
                requestContext.abortWith(rejection)
            } else {
                requestContext.setProperty(VERIFIED_PROPERTY, true)
            }
        }
    }

    internal companion object {
        const val CSRF_HEADER_NAME = "X-Client-Channel"
        const val CSRF_HEADER_VALUE = "web"
        const val VERIFIED_PROPERTY = "api.quarkus.web.auth.origin.verified"
        private const val ORIGIN_HEADER = "Origin"
        private const val SEC_FETCH_SITE_HEADER = "Sec-Fetch-Site"
        private const val SAME_ORIGIN = "same-origin"
        private const val WEB_AUTH_ROOT = "/auth/web"
        private const val WEB_AUTH_PREFIX = "/auth/web/"
        private val MULTI_SLASH_REGEX = Regex("/+")

        fun evaluateGuard(
            method: String,
            httpRequest: HttpServerRequest,
            policy: WebAuthPolicy,
        ): Response? =
            when {
                !policy.enabled -> {
                    AuthApiErrors.errorResponse(
                        Response.Status.NOT_FOUND,
                        MessageKeys.ERROR_COMMON_NOT_FOUND,
                    )
                }

                method == "POST" && !isSameOriginCsrfValid(httpRequest, policy) -> {
                    AuthApiErrors.errorResponse(
                        Response.Status.FORBIDDEN,
                        MessageKeys.ERROR_AUTH_WEB_ORIGIN_REJECTED,
                    )
                }

                else -> {
                    null
                }
            }

        fun isWebAuthPath(path: String): Boolean = path == WEB_AUTH_ROOT || path.startsWith(WEB_AUTH_PREFIX)

        fun isSameOriginCsrfValid(
            httpRequest: HttpServerRequest,
            policy: WebAuthPolicy,
        ): Boolean {
            val origin = singleHeaderValue(httpRequest, ORIGIN_HEADER)
            val channelHeader = singleHeaderValue(httpRequest, CSRF_HEADER_NAME)
            val secFetchSites =
                httpRequest
                    .headers()
                    ?.getAll(SEC_FETCH_SITE_HEADER)
                    .orEmpty()
            val secFetchValid =
                secFetchSites.isEmpty() ||
                    (secFetchSites.size == 1 && secFetchSites[0].trim().equals(SAME_ORIGIN, ignoreCase = true))
            val originValid = origin != null && origin in policy.allowedOrigins
            val channelValid =
                channelHeader != null && channelHeader.trim().equals(CSRF_HEADER_VALUE, ignoreCase = true)
            return originValid && channelValid && secFetchValid
        }

        fun normalizedPath(rawPath: String): String {
            val collapsed = rawPath.replace(MULTI_SLASH_REGEX, "/")
            val prefixed = if (collapsed.startsWith('/')) collapsed else "/$collapsed"
            val withoutMatrix =
                prefixed
                    .split('/')
                    .joinToString("/") { segment -> segment.substringBefore(';') }
            return if (withoutMatrix.length > 1) withoutMatrix.trimEnd('/') else withoutMatrix
        }

        private fun singleHeaderValue(
            httpRequest: HttpServerRequest,
            name: String,
        ): String? =
            httpRequest
                .headers()
                ?.getAll(name)
                .orEmpty()
                .singleOrNull()
    }
}

/**
 * Post-matching fail-closed barrier bound directly to `@WebAuthGuarded`
 * resources so no double-slash, matrix-parameter or root-path mismatch can
 * ever bypass [WebAuthOriginFilter].
 */
@Provider
@WebAuthGuarded
@Priority(Priorities.AUTHORIZATION - WEB_AUTH_POST_MATCH_PRIORITY_OFFSET)
class WebAuthPostMatchGuardFilter(
    private val webAuthPolicy: WebAuthPolicy,
) : ContainerRequestFilter {
    @Context
    lateinit var httpRequest: HttpServerRequest

    override fun filter(requestContext: ContainerRequestContext) {
        val method = requestContext.method.uppercase()
        if (method != "OPTIONS" && requestContext.getProperty(WebAuthOriginFilter.VERIFIED_PROPERTY) != true) {
            val rejection = WebAuthOriginFilter.evaluateGuard(method, httpRequest, webAuthPolicy)
            if (rejection != null) {
                requestContext.abortWith(rejection)
            } else {
                requestContext.setProperty(WebAuthOriginFilter.VERIFIED_PROPERTY, true)
            }
        }
    }
}

private const val WEB_AUTH_FILTER_PRIORITY_OFFSET = 20
private const val WEB_AUTH_POST_MATCH_PRIORITY_OFFSET = 5
