package br.com.brunno.shared.error

import br.com.brunno.features.auth.application.SessionNotFoundException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.ExceptionMapper
import jakarta.ws.rs.ext.Provider

@Provider
class SessionNotFoundExceptionMapper : ExceptionMapper<SessionNotFoundException> {
    override fun toResponse(exception: SessionNotFoundException): Response =
        Response
            .status(Response.Status.NOT_FOUND)
            .type(MediaType.APPLICATION_JSON)
            .entity(
                ApiErrorResponse(
                    title = "Not Found",
                    status = 404,
                    detail = "Session not found",
                ),
            ).build()
}
