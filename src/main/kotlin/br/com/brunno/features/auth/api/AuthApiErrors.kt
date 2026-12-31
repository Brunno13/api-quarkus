package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.application.InvalidCredentialsException
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.LoginRateLimitExceededException
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.InvalidCredentialsExceptionMapper
import br.com.brunno.shared.error.LoginRateLimitExceededExceptionMapper
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
import jakarta.validation.ConstraintViolationException
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.jwt.JsonWebToken
import org.jboss.logging.Logger
import java.util.UUID

/**
 * Error-response and request-extraction helpers shared by the auth resources.
 * Parser, storage and signing exceptions are never forwarded to the client:
 * every branch produces a fixed, generic response.
 */
internal object AuthApiErrors {
    private const val SID_CLAIM = "sid"
    private const val INVALID_TOKEN_REASON = "Invalid session token"
    private const val MAX_CLIENT_IP_LENGTH = 64
    private val credentialsMapper = InvalidCredentialsExceptionMapper()
    private val rateLimitMapper = LoginRateLimitExceededExceptionMapper()

    fun mapLoginFailure(
        failure: Exception,
        log: Logger,
        internalLogMessage: String,
    ): Response {
        val invalidRequest = { badRequest(MessageKeys.ERROR_AUTH_INVALID_LOGIN_REQUEST) }
        val failedLogin = {
            log.error(internalLogMessage)
            errorResponse(
                Response.Status.INTERNAL_SERVER_ERROR,
                MessageKeys.ERROR_AUTH_LOGIN_PROCESSING_FAILED,
            )
        }
        return when (failure) {
            is InvalidCredentialsException -> credentialsMapper.toResponse(failure)
            is LoginRateLimitExceededException -> rateLimitMapper.toResponse(failure)
            is ConstraintViolationException, is MismatchedInputException -> invalidRequest()
            is WebApplicationException -> httpError(failure, invalidRequest, failedLogin)
            else -> failedLogin()
        }
    }

    /**
     * Reads the direct network peer unless Quarkus reverse-proxy forwarding
     * is explicitly enabled and restricted. Never parses forwarding headers.
     */
    fun verifiedClientIp(httpRequest: HttpServerRequest): String =
        optionalClientIp(httpRequest)
            ?: throw IllegalStateException("Client address is unavailable")

    /** Optional audit-only peer address for refresh endpoints (never fails closed if absent). */
    fun optionalClientIp(httpRequest: HttpServerRequest): String? =
        httpRequest
            .remoteAddress()
            ?.hostAddress()
            ?.takeIf { it.isNotBlank() && it.length <= MAX_CLIENT_IP_LENGTH }

    /** Extracts canonical `sub` and `sid` UUIDs from the verified JWT principal. */
    fun authenticatedSessionIds(identity: SecurityIdentity): Pair<UUID, UUID> {
        val principal =
            identity.principal as? JsonWebToken
                ?: throw InvalidSessionException(INVALID_TOKEN_REASON)

        val subject = principal.subject?.let(::canonicalSessionUuid)
        val sidClaim = principal.getClaim<Any?>(SID_CLAIM)
        val sessionId = (sidClaim as? String)?.let(::canonicalSessionUuid)

        if (subject == null || sessionId == null) {
            throw InvalidSessionException(INVALID_TOKEN_REASON)
        }
        return subject to sessionId
    }

    fun errorResponse(
        status: Response.Status,
        detailKey: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey))
            .build()

    fun badRequest(detailKey: String): Response = errorResponse(Response.Status.BAD_REQUEST, detailKey)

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
                errorResponse(Response.Status.NOT_ACCEPTABLE, MessageKeys.ERROR_COMMON_NOT_ACCEPTABLE)
            }

            Response.Status.UNSUPPORTED_MEDIA_TYPE.statusCode -> {
                errorResponse(Response.Status.UNSUPPORTED_MEDIA_TYPE, MessageKeys.ERROR_COMMON_UNSUPPORTED_MEDIA_TYPE)
            }

            else -> {
                fallback()
            }
        }
}
