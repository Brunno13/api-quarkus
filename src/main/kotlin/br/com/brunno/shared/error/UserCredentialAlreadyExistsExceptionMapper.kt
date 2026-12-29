package br.com.brunno.shared.error

import br.com.brunno.features.auth.domain.UserCredentialAlreadyExistsException
import br.com.brunno.shared.i18n.MessageKeys
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.ExceptionMapper
import jakarta.ws.rs.ext.Provider

@Provider
class UserCredentialAlreadyExistsExceptionMapper : ExceptionMapper<UserCredentialAlreadyExistsException> {
    override fun toResponse(exception: UserCredentialAlreadyExistsException): Response =
        Response
            .status(Response.Status.CONFLICT)
            .type(MediaType.APPLICATION_JSON)
            .entity(
                ApiErrorResponse.localized(
                    title = "Conflict",
                    status = 409,
                    detailKey = MessageKeys.ERROR_AUTH_USER_CREDENTIAL_EXISTS,
                ),
            ).build()
}
