package br.com.brunno.features.auth.api

import br.com.brunno.shared.error.ApiErrorResponse
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response

/**
 * Error-response mapping shared by the auth resources. Parser, storage and
 * signing exceptions are never forwarded to the client: every branch
 * produces a fixed, generic response.
 */
internal object AuthApiErrors {
    fun errorResponse(
        status: Response.Status,
        detail: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse(status.reasonPhrase, status.statusCode, detail))
            .build()

    fun badRequest(detail: String): Response = errorResponse(Response.Status.BAD_REQUEST, detail)

    // The Quarkus JSON reader also wraps malformed input in a plain
    // WebApplicationException; only the known statuses get specific details.
    fun httpError(
        failure: WebApplicationException,
        invalidRequest: () -> Response,
        fallback: () -> Response,
    ): Response =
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
                fallback()
            }
        }
}
