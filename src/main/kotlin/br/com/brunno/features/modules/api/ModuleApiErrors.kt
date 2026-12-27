package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.domain.FeatureAccessDeniedException
import br.com.brunno.features.modules.domain.FeatureDisabledException
import br.com.brunno.features.modules.domain.FeatureGroupNotFoundException
import br.com.brunno.features.modules.domain.FeatureNotFoundException
import br.com.brunno.features.modules.domain.HomeWidgetNotFoundException
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.features.modules.domain.ModuleConflictException
import br.com.brunno.features.modules.domain.ModuleUserNotFoundException
import br.com.brunno.shared.error.ApiErrorResponse
import com.fasterxml.jackson.core.JsonProcessingException
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.validation.ConstraintViolationException
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.HttpHeaders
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
        detail: String,
        code: String? = null,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse(status.reasonPhrase, status.statusCode, detail, code))
            .build()

    fun featureDisabledResponse(): Response =
        errorResponse(
            status = Response.Status.FORBIDDEN,
            detail = "This feature is currently unavailable",
            code = FEATURE_DISABLED_CODE,
        )

    fun featureAccessDeniedResponse(): Response =
        errorResponse(
            status = Response.Status.FORBIDDEN,
            detail = "Access to this feature is not permitted",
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

            is InvalidModuleDataException -> {
                errorResponse(Response.Status.BAD_REQUEST, "Invalid module request")
            }

            is FeatureGroupNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "Feature group not found")
            }

            is FeatureNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "Feature not found")
            }

            is HomeWidgetNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "Home widget not found")
            }

            is ModuleUserNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "User not found")
            }

            is ModuleConflictException -> {
                errorResponse(Response.Status.CONFLICT, "Feature group still contains features")
            }

            is ConstraintViolationException, is JsonProcessingException -> {
                errorResponse(Response.Status.BAD_REQUEST, "Invalid module request")
            }

            else -> {
                null
            }
        }

    private fun mapFrameworkError(failure: Exception): Response =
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
                mapWebStatus(failure)
            }

            else -> {
                internalError(failure)
            }
        }

    private fun mapWebStatus(failure: WebApplicationException): Response =
        when (failure.response.status) {
            Response.Status.BAD_REQUEST.statusCode -> {
                errorResponse(Response.Status.BAD_REQUEST, "Invalid module request")
            }

            Response.Status.NOT_FOUND.statusCode -> {
                errorResponse(Response.Status.NOT_FOUND, "Module resource not found")
            }

            Response.Status.METHOD_NOT_ALLOWED.statusCode -> {
                errorResponse(Response.Status.METHOD_NOT_ALLOWED, "HTTP method is not allowed")
            }

            Response.Status.NOT_ACCEPTABLE.statusCode -> {
                errorResponse(Response.Status.NOT_ACCEPTABLE, "Requested response media type is not supported")
            }

            Response.Status.REQUEST_ENTITY_TOO_LARGE.statusCode -> {
                Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE).build()
            }

            Response.Status.UNSUPPORTED_MEDIA_TYPE.statusCode -> {
                errorResponse(Response.Status.UNSUPPORTED_MEDIA_TYPE, "Request media type is not supported")
            }

            else -> {
                internalError(failure)
            }
        }

    private fun internalError(failure: Exception): Response {
        log.errorf("Module processing failed (exception=%s)", failure.javaClass.simpleName)
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, "Module processing failed")
    }
}
