package br.com.brunno.shared.error

import br.com.brunno.features.auth.application.InvalidSessionException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.ExceptionMapper
import jakarta.ws.rs.ext.Provider

@Provider
class InvalidSessionExceptionMapper : ExceptionMapper<InvalidSessionException> {
    override fun toResponse(exception: InvalidSessionException): Response =
        Response
            .status(Response.Status.UNAUTHORIZED)
            .type(MediaType.APPLICATION_JSON)
            .entity(
                ApiErrorResponse(
                    title = "Unauthorized",
                    status = 401,
                    detail = exception.reason,
                ),
            ).build()
}
