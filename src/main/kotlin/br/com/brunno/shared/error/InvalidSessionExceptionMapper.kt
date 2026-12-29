package br.com.brunno.shared.error

import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.shared.i18n.MessageKeys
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
                ApiErrorResponse.localized(
                    title = "Unauthorized",
                    status = 401,
                    detailKey = MessageKeys.sessionReasonKey(exception.reason),
                ),
            ).build()
}
