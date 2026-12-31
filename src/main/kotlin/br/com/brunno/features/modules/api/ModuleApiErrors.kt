package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.domain.FeatureAccessDeniedException
import br.com.brunno.features.modules.domain.FeatureDisabledException
import br.com.brunno.features.modules.domain.FeatureGroupNotFoundException
import br.com.brunno.features.modules.domain.FeatureNotFoundException
import br.com.brunno.features.modules.domain.HomeWidgetNotFoundException
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.features.modules.domain.ModuleConflictException
import br.com.brunno.features.modules.domain.ModuleUserNotFoundException
import br.com.brunno.shared.admin.InvalidPaginationException
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.HttpStatusErrorSupport
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.core.JsonProcessingException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.validation.ConstraintViolationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.jboss.logging.Logger
import java.util.UUID

internal object ModuleApiErrors {
    const val FEATURE_ACCESS_DENIED_CODE = "FEATURE_ACCESS_DENIED"
    const val FEATURE_DISABLED_CODE = "FEATURE_DISABLED"
    private val log: Logger = Logger.getLogger(ModuleApiErrors::class.java)

    fun requireUserId(identity: SecurityIdentity): UUID {
        val subject =
            (identity.principal as? JWTCallerPrincipal)?.subject
                ?: throw UnauthorizedException()
        return runCatching { UUID.fromString(subject) }
            .getOrElse { throw UnauthorizedException() }
    }

    fun errorResponse(
        status: Response.Status,
        detailKey: String,
        code: String? = null,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey, code))
            .build()

    fun featureDisabledResponse(): Response =
        errorResponse(
            status = Response.Status.FORBIDDEN,
            detailKey = MessageKeys.ERROR_FEATURE_DISABLED,
            code = FEATURE_DISABLED_CODE,
        )

    fun featureAccessDeniedResponse(): Response =
        errorResponse(
            status = Response.Status.FORBIDDEN,
            detailKey = MessageKeys.ERROR_FEATURE_ACCESS_DENIED,
            code = FEATURE_ACCESS_DENIED_CODE,
        )

    fun mapError(failure: Exception): Response = mapDomainError(failure) ?: mapFrameworkError(failure)

    private fun mapDomainError(failure: Exception): Response? =
        when (failure) {
            is FeatureDisabledException -> {
                featureDisabledResponse()
            }

            is FeatureAccessDeniedException -> {
                featureAccessDeniedResponse()
            }

            is InvalidPaginationException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_ADMIN_INVALID_PAGINATION)
            }

            is InvalidModuleDataException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_MODULE_INVALID_REQUEST)
            }

            is FeatureGroupNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_MODULE_GROUP_NOT_FOUND)
            }

            is FeatureNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_MODULE_FEATURE_NOT_FOUND)
            }

            is HomeWidgetNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_MODULE_HOME_WIDGET_NOT_FOUND)
            }

            is ModuleUserNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_MODULE_USER_NOT_FOUND)
            }

            is ModuleConflictException -> {
                errorResponse(Response.Status.CONFLICT, MessageKeys.ERROR_MODULE_GROUP_NOT_EMPTY)
            }

            is ConstraintViolationException, is JsonProcessingException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_MODULE_INVALID_REQUEST)
            }

            else -> {
                null
            }
        }

    private fun mapFrameworkError(failure: Exception): Response =
        HttpStatusErrorSupport.mapFrameworkError(
            failure = failure,
            badRequestKey = MessageKeys.ERROR_MODULE_INVALID_REQUEST,
            notFoundKey = MessageKeys.ERROR_MODULE_RESOURCE_NOT_FOUND,
            fallback = { internalError(failure) },
        )

    private fun internalError(failure: Exception): Response {
        log.errorf("Module processing failed (exception=%s)", failure.javaClass.simpleName)
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_MODULE_PROCESSING_FAILED)
    }
}
