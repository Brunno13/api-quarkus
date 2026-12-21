package br.com.brunno.features.users.api

import br.com.brunno.features.users.api.dto.ProfileResponse
import br.com.brunno.features.users.api.dto.UpdateProfileRequest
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
        val uploaded = file?.uploadedFile() ?: throw InvalidAvatarException("missing file part")
        if (Files.notExists(uploaded) || Files.size(uploaded) !in 1L..ProfileLimits.MAX_AVATAR_BYTES) {
            throw InvalidAvatarException("invalid file size")
        }
        val content = Files.readAllBytes(uploaded)
        return ProfileResponse.from(replaceAvatarUseCase.execute(userId(), content))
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
    fun deleteAvatar(): Response {
        removeAvatarUseCase.execute(userId())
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
        return when (failure) {
            is InvalidProfileAccessTokenException -> {
                errorResponse(Response.Status.UNAUTHORIZED, "Invalid access token")
            }

            is ProfileUserNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "User not found")
            }

            is ProfileAvatarNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, "Avatar not found")
            }

            is InvalidAvatarException -> {
                errorResponse(Response.Status.BAD_REQUEST, "Invalid avatar image")
            }

            is InvalidProfileNameException -> {
                errorResponse(Response.Status.BAD_REQUEST, "Invalid profile name")
            }

            is ProfileConflictException -> {
                errorResponse(Response.Status.CONFLICT, "Profile was modified concurrently")
            }

            is AvatarStorageUnavailableException -> {
                errorResponse(Response.Status.SERVICE_UNAVAILABLE, "Avatar storage is unavailable")
            }

            is ConstraintViolationException, is MismatchedInputException -> {
                invalidRequest()
            }

            is AvatarStorageException -> {
                log.error("Avatar storage failed")
                failedProcessing()
            }

            is UnauthorizedException, is ForbiddenException, is WebApplicationException -> {
                httpError(failure)
            }

            else -> {
                failedProcessing()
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
                when (failure.response.status) {
                    Response.Status.BAD_REQUEST.statusCode -> {
                        invalidRequest()
                    }

                    Response.Status.REQUEST_ENTITY_TOO_LARGE.statusCode -> {
                        Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE).build()
                    }

                    else -> {
                        failedProcessing()
                    }
                }
            }

            else -> {
                failedProcessing()
            }
        }

    private fun invalidRequest(): Response = errorResponse(Response.Status.BAD_REQUEST, "Invalid profile request")

    private fun failedProcessing(): Response {
        log.error("Profile processing failed")
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, "Profile processing failed")
    }

    private fun errorResponse(
        status: Response.Status,
        detail: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse(status.reasonPhrase, status.statusCode, detail))
            .build()

    private companion object {
        val log: Logger = Logger.getLogger(ProfileResource::class.java)
    }
}
