package br.com.brunno.shared.i18n

import br.com.brunno.shared.error.ApiErrorResponse
import jakarta.annotation.Priority
import jakarta.enterprise.context.RequestScoped
import jakarta.ws.rs.Priorities
import jakarta.ws.rs.container.ContainerRequestContext
import jakarta.ws.rs.container.ContainerRequestFilter
import jakarta.ws.rs.container.ContainerResponseContext
import jakarta.ws.rs.container.ContainerResponseFilter
import jakarta.ws.rs.container.PreMatching
import jakarta.ws.rs.core.HttpHeaders
import jakarta.ws.rs.ext.Provider

/** Holds the resolved BCP 47 locale for the active HTTP request. */
@RequestScoped
class RequestLocaleContext {
    var locale: String = "en"
}

/**
 * Negotiates `Accept-Language` at the HTTP entry edge and translates
 * user-facing `ApiErrorResponse.detail` values exclusively at the HTTP exit
 * edge, emitting `Content-Language` and `Vary: Accept-Language` on every
 * response (AQK-30).
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION - LOCALE_FILTER_PRIORITY_OFFSET)
class RequestLocaleFilter(
    private val i18n: I18nService,
    private val localeContext: RequestLocaleContext,
) : ContainerRequestFilter,
    ContainerResponseFilter {
    override fun filter(requestContext: ContainerRequestContext) {
        val resolved = i18n.resolveLocale(requestContext.getHeaderString(HttpHeaders.ACCEPT_LANGUAGE))
        localeContext.locale = resolved
        requestContext.setProperty(REQUEST_LOCALE_PROPERTY, resolved)
    }

    override fun filter(
        requestContext: ContainerRequestContext,
        responseContext: ContainerResponseContext,
    ) {
        val locale =
            (requestContext.getProperty(REQUEST_LOCALE_PROPERTY) as? String)
                ?: i18n.resolveLocale(requestContext.getHeaderString(HttpHeaders.ACCEPT_LANGUAGE))
        responseContext.headers.putSingle(HttpHeaders.CONTENT_LANGUAGE, locale)
        appendVaryAcceptLanguage(responseContext)

        val entity = responseContext.entity
        if (entity is ApiErrorResponse && entity.detailKey != null) {
            val translated = i18n.translate(entity.detailKey, locale, entity.detailArgs)
            responseContext.entity =
                entity.copy(
                    detail = translated,
                    detailKey = null,
                    detailArgs = emptyMap(),
                )
        }
    }

    private fun appendVaryAcceptLanguage(responseContext: ContainerResponseContext) {
        val existing =
            responseContext.headers
                .get(HttpHeaders.VARY)
                ?.flatMap { it.toString().split(',') }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        if (existing.none { it.equals(HttpHeaders.ACCEPT_LANGUAGE, ignoreCase = true) }) {
            val updated = (existing + HttpHeaders.ACCEPT_LANGUAGE).joinToString(", ")
            responseContext.headers.putSingle(HttpHeaders.VARY, updated)
        }
    }

    companion object {
        const val REQUEST_LOCALE_PROPERTY = "api.quarkus.i18n.locale"
    }
}

private const val LOCALE_FILTER_PRIORITY_OFFSET = 100
