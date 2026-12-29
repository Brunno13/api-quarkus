package br.com.brunno.shared.error

import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.shared.i18n.MessageKeys
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.ExceptionMapper
import jakarta.ws.rs.ext.Provider

@Provider
class UserEmailAlreadyExistsExceptionMapper : ExceptionMapper<UserEmailAlreadyExistsException> {
    override fun toResponse(exception: UserEmailAlreadyExistsException): Response =
        Response
            .status(Response.Status.CONFLICT)
            .type(MediaType.APPLICATION_JSON)
            .entity(
                ApiErrorResponse.localized(
                    title = "Conflict",
                    status = 409,
                    detailKey = MessageKeys.ERROR_USER_EMAIL_ALREADY_EXISTS,
                ),
            ).build()
}
