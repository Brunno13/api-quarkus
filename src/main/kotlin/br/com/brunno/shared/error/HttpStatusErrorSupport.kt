package br.com.brunno.shared.error

import br.com.brunno.shared.i18n.MessageKeys
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.HttpHeaders
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response

/** Shared HTTP status mapping producing localized [ApiErrorResponse] payloads. */
object HttpStatusErrorSupport {
    fun mapFrameworkError(
        failure: Exception,
        badRequestKey: String,
        notFoundKey: String,
        fallback: () -> Response,
    ): Response =
        when (failure) {
            is UnauthorizedException -> {
                Response
                    .status(Response.Status.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .build()
            }

            is ForbiddenException -> {
                Response.status(Response.Status.FORBIDDEN).build()
            }

            is WebApplicationException -> {
                mapWebStatus(failure, badRequestKey, notFoundKey, fallback)
            }

            else -> {
                fallback()
            }
        }

    fun mapWebStatus(
        failure: WebApplicationException,
        badRequestKey: String,
        notFoundKey: String,
        fallback: () -> Response,
    ): Response =
        when (failure.response.status) {
            Response.Status.BAD_REQUEST.statusCode -> {
                json(Response.Status.BAD_REQUEST, badRequestKey)
            }

            Response.Status.NOT_FOUND.statusCode -> {
                json(Response.Status.NOT_FOUND, notFoundKey)
            }

            Response.Status.METHOD_NOT_ALLOWED.statusCode -> {
                json(Response.Status.METHOD_NOT_ALLOWED, MessageKeys.ERROR_COMMON_METHOD_NOT_ALLOWED)
            }

            Response.Status.NOT_ACCEPTABLE.statusCode -> {
                json(Response.Status.NOT_ACCEPTABLE, MessageKeys.ERROR_COMMON_NOT_ACCEPTABLE)
            }

            Response.Status.REQUEST_ENTITY_TOO_LARGE.statusCode -> {
                Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE).build()
            }

            Response.Status.UNSUPPORTED_MEDIA_TYPE.statusCode -> {
                json(Response.Status.UNSUPPORTED_MEDIA_TYPE, MessageKeys.ERROR_COMMON_UNSUPPORTED_MEDIA_TYPE)
            }

            else -> {
                fallback()
            }
        }

    private fun json(
        status: Response.Status,
        detailKey: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey))
            .build()
}
