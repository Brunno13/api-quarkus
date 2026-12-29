package br.com.brunno.features.users.api

import br.com.brunno.features.users.api.dto.ProfileResponse
import br.com.brunno.features.users.api.dto.UpdateProfileRequest
import br.com.brunno.features.users.application.AvatarChangeRateLimitAdmissionService
import br.com.brunno.features.users.application.AvatarRateLimitExceededException
import br.com.brunno.features.users.application.AvatarRateLimitUnavailableException
import br.com.brunno.features.users.application.GetMyAvatarUseCase
import br.com.brunno.features.users.application.GetMyProfileUseCase
import br.com.brunno.features.users.application.InvalidAvatarException
import br.com.brunno.features.users.application.InvalidProfileAccessTokenException
import br.com.brunno.features.users.application.InvalidProfileNameException
import br.com.brunno.features.users.application.ProfileAvatarNotFoundException
import br.com.brunno.features.users.application.ProfileConflictException
import br.com.brunno.features.users.application.ProfileLimits
import br.com.brunno.features.users.application.ProfileUserNotFoundException
import br.com.brunno.features.users.application.RemoveMyAvatarUseCase
import br.com.brunno.features.users.application.ReplaceMyAvatarUseCase
import br.com.brunno.features.users.application.UpdateMyProfileNameUseCase
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.AvatarStorageUnavailableException
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.Authenticated
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.common.annotation.Blocking
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import io.vertx.ext.web.RoutingContext
import jakarta.inject.Inject
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.FormParam
import jakarta.ws.rs.GET
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType
import org.eclipse.microprofile.openapi.annotations.headers.Header
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.media.SchemaProperty
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.multipart.FileUpload
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.nio.file.Files
import java.util.UUID

/**
 * Self-profile endpoints. The owner is always the `sub` of the verified
 * access token; no endpoint accepts a user identifier from the client, so
 * cross-account access is impossible by construction.
 */
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
@Path("/profile/me")
@Authenticated
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Profile", description = "Authenticated self-profile endpoints")
@APIResponses(
    value = [
        APIResponse(
            responseCode = "401",
            description = "Missing or invalid access token",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
        APIResponse(
            responseCode = "404",
            description = "Authenticated user or avatar not found",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
        APIResponse(
            responseCode = "409",
            description = "Profile changed concurrently",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
        APIResponse(
            responseCode = "500",
            description = "Profile or avatar storage processing failed",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
        APIResponse(
            responseCode = "503",
            description = "Avatar storage unavailable",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
    ],
)
class ProfileResource(
    private val getProfileUseCase: GetMyProfileUseCase,
    private val updateNameUseCase: UpdateMyProfileNameUseCase,
    private val replaceAvatarUseCase: ReplaceMyAvatarUseCase,
    private val getAvatarUseCase: GetMyAvatarUseCase,
    private val removeAvatarUseCase: RemoveMyAvatarUseCase,
    private val avatarRateLimitAdmissionService: AvatarChangeRateLimitAdmissionService,
    private val identity: SecurityIdentity,
) {
    @Inject
    lateinit var routingContext: RoutingContext

    @GET
    @Operation(
        summary = "Get my profile",
        description =
            "Returns the authenticated user's name, email and avatar metadata. " +
                "The avatar field is null when no photo has been uploaded.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Profile",
        content = [Content(schema = Schema(implementation = ProfileResponse::class))],
    )
    fun me(): ProfileResponse = ProfileResponse.from(getProfileUseCase.execute(userId()))

    @PUT
    @Operation(
        summary = "Update my name",
        description =
            "Replaces the authenticated user's name (1-100 characters after trimming). " +
                "Email and roles cannot be changed here.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Profile updated",
        content = [Content(schema = Schema(implementation = ProfileResponse::class))],
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid name",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun updateName(
        @Valid request: UpdateProfileRequest,
    ): ProfileResponse = ProfileResponse.from(updateNameUseCase.execute(userId(), request.name))

    @PUT
    @Path("/avatar")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Operation(
        summary = "Replace my avatar",
        description =
            "Uploads a new profile photo in the multipart field \"file\". Content is validated from its real bytes " +
                "(static PNG only; up to 2 MiB and 4096x4096 px); the claimed type and file name are ignored. " +
                "The previous photo is preserved when the upload or the reference swap fails.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Avatar replaced",
        content = [Content(schema = Schema(implementation = ProfileResponse::class))],
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid avatar image",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(responseCode = "413", description = "HTTP request exceeds the configured limit (3 MiB by default)")
    @APIResponse(
        responseCode = "429",
        description = "Avatar upload rate limit exceeded",
        headers = [
            Header(
                name = "Retry-After",
                description = "Seconds until reset",
                schema = Schema(type = SchemaType.INTEGER),
            ),
        ],
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @RequestBody(
        required = true,
        content = [
            Content(
                mediaType = MediaType.MULTIPART_FORM_DATA,
                schema =
                    Schema(
                        type = SchemaType.OBJECT,
                        requiredProperties = ["file"],
                        properties = [SchemaProperty(name = "file", type = SchemaType.STRING, format = "binary")],
                    ),
            ),
        ],
    )
    @Blocking
    fun uploadAvatar(
        @FormParam("file") file: FileUpload?,
    ): ProfileResponse {
        val owner = userId()
        avatarRateLimitAdmissionService.reserve(owner, routingContext.verifiedClientIp())
        val uploaded = file?.uploadedFile() ?: throw InvalidAvatarException("missing file part")
        if (Files.notExists(uploaded) || Files.size(uploaded) !in 1L..ProfileLimits.MAX_AVATAR_BYTES) {
            throw InvalidAvatarException("invalid file size")
        }
        val content = Files.readAllBytes(uploaded)
        return ProfileResponse.from(replaceAvatarUseCase.execute(owner, content))
    }

    @GET
    @Path("/avatar")
    @Produces("image/png")
    @Operation(
        summary = "Get my avatar",
        description =
            "Returns the authenticated user's avatar bytes with the detected content type. " +
                "There is no public URL: this endpoint requires a valid access token.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Private PNG avatar",
        content = [Content(mediaType = "image/png", schema = Schema(type = SchemaType.STRING, format = "binary"))],
    )
    fun downloadAvatar(): Response {
        val stored = getAvatarUseCase.execute(userId())
        return Response
            .ok(stored.content)
            .type(stored.contentType)
            .header("X-Content-Type-Options", "nosniff")
            .build()
    }

    @DELETE
    @Path("/avatar")
    @Operation(
        summary = "Remove my avatar",
        description =
            "Clears the authenticated user's avatar reference. Idempotent: removing when no avatar exists succeeds.",
    )
    @APIResponse(responseCode = "204", description = "Avatar removed")
    @APIResponse(
        responseCode = "429",
        description = "Avatar removal rate limit exceeded",
        headers = [
            Header(
                name = "Retry-After",
                description = "Seconds until window resets",
                schema = Schema(type = SchemaType.INTEGER),
            ),
        ],
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun deleteAvatar(): Response {
        val owner = userId()
        avatarRateLimitAdmissionService.reserve(owner, routingContext.verifiedClientIp())
        removeAvatarUseCase.execute(owner)
        return Response.noContent().build()
    }

    private fun userId(): UUID {
        val subject =
            (identity.principal as? JWTCallerPrincipal)?.subject
                ?: throw InvalidProfileAccessTokenException()
        return runCatching { UUID.fromString(subject) }.getOrElse { throw InvalidProfileAccessTokenException() }
    }

    // Scoped to this resource. Storage, parser and persistence exceptions are
    // never forwarded: every branch produces a fixed, generic response.
    @ServerExceptionMapper
    fun profileError(failure: Exception): Response {
        // Vert.x can already have ended a chunked upload with 413 before the parser fails.
        val response = routingContext.response()
        if (response.ended()) return Response.status(response.statusCode).build()
        return mapClientProfileError(failure)
            ?: when (failure) {
                is AvatarRateLimitUnavailableException -> {
                    log.errorf(
                        "Avatar rate-limit check failed (cause=%s)",
                        failure.cause?.javaClass?.simpleName ?: "none",
                    )
                    errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_PROFILE_PROCESSING_FAILED)
                }

                is AvatarStorageUnavailableException -> {
                    errorResponse(
                        Response.Status.SERVICE_UNAVAILABLE,
                        MessageKeys.ERROR_PROFILE_AVATAR_STORAGE_UNAVAILABLE,
                    )
                }

                is AvatarStorageException -> {
                    log.errorf(
                        "Avatar storage failed (cause=%s)",
                        failure.cause?.javaClass?.simpleName ?: "none",
                    )
                    errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_PROFILE_PROCESSING_FAILED)
                }

                is UnauthorizedException, is ForbiddenException, is WebApplicationException -> {
                    httpError(failure)
                }

                else -> {
                    failedProcessing(failure)
                }
            }
    }

    private fun httpError(failure: Exception): Response =
        when (failure) {
            is UnauthorizedException -> {
                Response.status(Response.Status.UNAUTHORIZED).build()
            }

            is ForbiddenException -> {
                Response.status(Response.Status.FORBIDDEN).build()
            }

            is WebApplicationException -> {
                mapWebApplicationError(failure) ?: failedProcessing(failure)
            }

            else -> {
                failedProcessing(failure)
            }
        }

    private fun failedProcessing(failure: Exception): Response {
        log.errorf("Profile processing failed (exception=%s)", failure.javaClass.simpleName)
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_PROFILE_PROCESSING_FAILED)
    }

    private fun errorResponse(
        status: Response.Status,
        detailKey: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey))
            .build()

    private companion object {
        val log: Logger = Logger.getLogger(ProfileResource::class.java)
    }
}

private fun RoutingContext.verifiedClientIp(): String =
    request()
        .remoteAddress()
        ?.hostAddress()
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= AvatarChangeRateLimitAdmissionService.MAX_CLIENT_IP_LENGTH }
        ?: throw IllegalStateException("Verified client IP is unavailable")

private fun mapClientProfileError(failure: Exception): Response? =
    when (failure) {
        is InvalidProfileAccessTokenException -> {
            jsonErrorResponse(Response.Status.UNAUTHORIZED, MessageKeys.ERROR_AUTH_INVALID_TOKEN)
        }

        is ProfileUserNotFoundException -> {
            jsonErrorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_PROFILE_USER_NOT_FOUND)
        }

        is ProfileAvatarNotFoundException -> {
            jsonErrorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_PROFILE_AVATAR_NOT_FOUND)
        }

        is InvalidAvatarException -> {
            jsonErrorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_PROFILE_INVALID_AVATAR)
        }

        is InvalidProfileNameException -> {
            jsonErrorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_PROFILE_INVALID_NAME)
        }

        is ProfileConflictException -> {
            jsonErrorResponse(Response.Status.CONFLICT, MessageKeys.ERROR_PROFILE_CONFLICT)
        }

        is ConstraintViolationException, is MismatchedInputException -> {
            jsonErrorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_PROFILE_INVALID_REQUEST)
        }

        else -> {
            if (isFileTooLargeError(failure)) {
                Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE).build()
            } else if (isMalformedMultipartError(failure)) {
                jsonErrorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_PROFILE_INVALID_REQUEST)
            } else if (failure is AvatarRateLimitExceededException) {
                Response
                    .status(Response.Status.TOO_MANY_REQUESTS)
                    .header("Retry-After", failure.retryAfterSeconds.toString())
                    .type(MediaType.APPLICATION_JSON_TYPE)
                    .entity(
                        ApiErrorResponse.localized(
                            Response.Status.TOO_MANY_REQUESTS.reasonPhrase,
                            Response.Status.TOO_MANY_REQUESTS.statusCode,
                            MessageKeys.ERROR_PROFILE_TOO_MANY_AVATAR_ATTEMPTS,
                        ),
                    ).build()
            } else {
                null
            }
        }
    }

private const val MAX_CAUSE_DEPTH = 8
private const val RESTEASY_MULTIPART_PREFIX = "org.jboss.resteasy.reactive.server.core.multipart."
private const val NETTY_MULTIPART_PREFIX = "io.netty.handler.codec.http.multipart."
private const val FILE_TOO_LARGE_CLASS = "${RESTEASY_MULTIPART_PREFIX}MultiPartParserDefinition\$FileTooLargeException"
private val TRUNCATED_MULTIPART_MESSAGES =
    setOf(
        "Connection terminated parsing multipart request",
        "Connection terminated reading multipart data",
    )

private fun isFileTooLargeError(failure: Throwable): Boolean =
    anyInCauseChain(failure) { current -> current.javaClass.name == FILE_TOO_LARGE_CLASS }

private fun isMalformedMultipartError(failure: Throwable): Boolean =
    anyInCauseChain(failure) { current ->
        val className = current.javaClass.name
        val isMultipartException =
            className.startsWith(NETTY_MULTIPART_PREFIX) ||
                className.startsWith("${RESTEASY_MULTIPART_PREFIX}MultipartParser$") ||
                className == "org.jboss.resteasy.reactive.server.multipart.MultipartPartReadingException"
        val isTruncatedMultipartIo = current is java.io.IOException && current.message in TRUNCATED_MULTIPART_MESSAGES
        isMultipartException || isTruncatedMultipartIo
    }

private fun anyInCauseChain(
    root: Throwable,
    predicate: (Throwable) -> Boolean,
): Boolean {
    var current: Throwable? = root
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        if (predicate(current)) return true
        current = current.cause
        depth++
    }
    return false
}

private fun mapWebApplicationError(failure: WebApplicationException): Response? =
    when (failure.response.status) {
        Response.Status.BAD_REQUEST.statusCode -> {
            jsonErrorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_PROFILE_INVALID_REQUEST)
        }

        Response.Status.METHOD_NOT_ALLOWED.statusCode -> {
            jsonErrorResponse(Response.Status.METHOD_NOT_ALLOWED, MessageKeys.ERROR_COMMON_METHOD_NOT_ALLOWED)
        }

        Response.Status.NOT_ACCEPTABLE.statusCode -> {
            jsonErrorResponse(Response.Status.NOT_ACCEPTABLE, MessageKeys.ERROR_COMMON_NOT_ACCEPTABLE)
        }

        Response.Status.REQUEST_ENTITY_TOO_LARGE.statusCode -> {
            Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE).build()
        }

        Response.Status.UNSUPPORTED_MEDIA_TYPE.statusCode -> {
            jsonErrorResponse(Response.Status.UNSUPPORTED_MEDIA_TYPE, MessageKeys.ERROR_COMMON_UNSUPPORTED_MEDIA_TYPE)
        }

        else -> {
            null
        }
    }

private fun jsonErrorResponse(
    status: Response.Status,
    detailKey: String,
): Response =
    Response
        .status(status)
        .type(MediaType.APPLICATION_JSON_TYPE)
        .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey))
        .build()
