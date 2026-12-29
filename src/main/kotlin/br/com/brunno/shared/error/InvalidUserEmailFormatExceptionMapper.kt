package br.com.brunno.shared.error

import br.com.brunno.features.users.application.InvalidUserEmailFormatException
import br.com.brunno.shared.i18n.MessageKeys
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.ExceptionMapper
import jakarta.ws.rs.ext.Provider

@Provider
class InvalidUserEmailFormatExceptionMapper : ExceptionMapper<InvalidUserEmailFormatException> {
    override fun toResponse(exception: InvalidUserEmailFormatException): Response =
        Response
            .status(Response.Status.BAD_REQUEST)
            .type(MediaType.APPLICATION_JSON)
            .entity(
                ApiErrorResponse.localized(
                    title = "Bad Request",
                    status = 400,
                    detailKey = MessageKeys.ERROR_USER_INVALID_EMAIL_FORMAT,
                ),
            ).build()
}
