package br.com.brunno.features.users.api

import br.com.brunno.features.users.api.dto.CreateUserRequest
import br.com.brunno.features.users.api.dto.ResetUserPasswordRequest
import br.com.brunno.features.users.api.dto.UpdateUserRequest
import br.com.brunno.features.users.api.dto.UpdateUserStatusRequest
import br.com.brunno.features.users.api.dto.UserResponse
import br.com.brunno.features.users.application.CreateUserUseCase
import br.com.brunno.features.users.application.InvalidUserEmailFormatException
import br.com.brunno.features.users.application.UserAdminUseCases
import br.com.brunno.features.users.domain.UserAdminConflictException
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserInvalidAdminRequestException
import br.com.brunno.features.users.domain.UserInvalidPasswordException
import br.com.brunno.features.users.domain.UserNotFoundException
import br.com.brunno.features.users.domain.UserRole
import br.com.brunno.shared.admin.InvalidPaginationException
import br.com.brunno.shared.admin.PageResponse
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.HttpStatusErrorSupport
import br.com.brunno.shared.i18n.MessageKeys
import com.fasterxml.jackson.core.JsonProcessingException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.annotation.security.RolesAllowed
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DefaultValue
import jakarta.ws.rs.GET
import jakarta.ws.rs.POST
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.util.UUID

@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
@Path("/users")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed("ADMIN")
@Tag(name = "Users", description = "User administration endpoints")
@APIResponse(responseCode = "400", description = "Invalid user or pagination request")
@APIResponse(responseCode = "401", description = "Missing or revoked admin session")
@APIResponse(responseCode = "403", description = "ADMIN role required")
@APIResponse(responseCode = "404", description = "User not found")
@APIResponse(responseCode = "409", description = "Email conflict or safety guard violation")
@APIResponse(responseCode = "500", description = "User operation failed")
class UserResource(
    private val userAdminUseCases: UserAdminUseCases,
    private val createUserUseCase: CreateUserUseCase,
    private val identity: SecurityIdentity,
) {
    @GET
    @Operation(
        summary = "List users (paginated)",
        description = "Lists users with optional safe search, role and enabled filters. Requires ADMIN.",
    )
    fun list(
        @QueryParam("page") @DefaultValue("0") page: Int,
        @QueryParam("size") @DefaultValue("20") size: Int,
        @QueryParam("q") search: String?,
        @QueryParam("role") rawRole: String?,
        @QueryParam("enabled") rawEnabled: String?,
    ): PageResponse<UserResponse> {
        PageResponse.validate(page, size)
        val role =
            rawRole?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { UserRole.valueOf(raw.uppercase()) }
                    .getOrElse { throw UserInvalidAdminRequestException("Invalid role filter") }
            }
        val enabled =
            when (rawEnabled?.trim()?.lowercase()) {
                null, "" -> null
                "true" -> true
                "false" -> false
                else -> throw UserInvalidAdminRequestException("Invalid enabled filter")
            }
        val result =
            userAdminUseCases.listPage(
                UserAdminQuery(
                    page = page,
                    size = size,
                    search = search,
                    role = role,
                    enabled = enabled,
                ),
            )
        return PageResponse.of(
            items = result.items.map(UserResponse::from),
            page = result.page,
            size = result.size,
            totalItems = result.totalItems,
        )
    }

    @GET
    @Path("/{id}")
    @Operation(
        summary = "Get user by ID",
        description = "Returns an enriched user profile by UUID. Requires ADMIN.",
    )
    fun getById(
        @PathParam("id") id: UUID,
    ): UserResponse = UserResponse.from(userAdminUseCases.getById(id))

    @POST
    @Operation(
        summary = "Create user",
        description =
            "Creates a user with optional roles (default USER) and optional initialPassword " +
                "(validated before persisting the user). Requires ADMIN.",
    )
    @APIResponse(responseCode = "201", description = "User created")
    fun create(
        @Valid request: CreateUserRequest?,
    ): Response {
        val actorId = requireActorId()
        val body = request ?: throw UserInvalidAdminRequestException("Request body is required")
        val command = body.toCommand()
        val user = createUserUseCase.execute(command)
        val hasCredentials = command.initialPassword != null || userAdminUseCases.hasCredentials(user.id)
        log.infof(
            "Admin created user (actorId=%s, targetUserId=%s, roles=%s, withPassword=%s)",
            actorId,
            user.id,
            user.roles
                .map { it.name }
                .sorted()
                .joinToString(","),
            command.initialPassword != null,
        )
        return Response
            .status(Response.Status.CREATED)
            .entity(UserResponse.from(user, hasCredentials))
            .build()
    }

    @PUT
    @Path("/{id}")
    @Operation(
        summary = "Update user profile and roles",
        description =
            "Updates name, email and roles. Forbids removing own ADMIN role or removing ADMIN from the " +
                "last active ADMIN account (409). Requires ADMIN.",
    )
    fun update(
        @PathParam("id") id: UUID,
        @Valid request: UpdateUserRequest?,
    ): UserResponse {
        val actorId = requireActorId()
        val body = request ?: throw UserInvalidAdminRequestException("Request body is required")
        val updated = userAdminUseCases.updateUser(id, body.name, body.email, body.parseRoles(), actorId)
        log.infof(
            "Admin updated user (actorId=%s, targetUserId=%s, roles=%s)",
            actorId,
            id,
            updated.user.roles
                .map { it.name }
                .sorted()
                .joinToString(","),
        )
        return UserResponse.from(updated)
    }

    @PUT
    @Path("/{id}/status")
    @Operation(
        summary = "Enable or disable a user account",
        description =
            "Disabling an account blocks login/refresh and revokes all active sessions immediately. " +
                "Forbids disabling self or the last active ADMIN account (409). Requires ADMIN.",
    )
    fun updateStatus(
        @PathParam("id") id: UUID,
        request: UpdateUserStatusRequest?,
    ): UserResponse {
        val actorId = requireActorId()
        val enabled = request?.enabled ?: throw UserInvalidAdminRequestException("enabled is required")
        val updated = userAdminUseCases.updateStatus(id, enabled, actorId)
        log.infof(
            "Admin updated user status (actorId=%s, targetUserId=%s, enabled=%s)",
            actorId,
            id,
            enabled,
        )
        return UserResponse.from(updated)
    }

    @PUT
    @Path("/{id}/password")
    @Operation(
        summary = "Reset or provision a user's password",
        description =
            "Sets a new strong password (15+ Unicode code points, max 72 UTF-8 bytes) and revokes " +
                "all active sessions of the target user immediately. Requires ADMIN.",
    )
    @APIResponse(responseCode = "204", description = "Password updated and target sessions revoked")
    fun resetPassword(
        @PathParam("id") id: UUID,
        request: ResetUserPasswordRequest?,
    ): Response {
        val actorId = requireActorId()
        val password = request?.password ?: throw UserInvalidPasswordException()
        userAdminUseCases.resetPassword(id, password)
        log.infof("Admin reset user password (actorId=%s, targetUserId=%s)", actorId, id)
        return Response.noContent().build()
    }

    @ServerExceptionMapper
    fun userError(failure: Exception): Response =
        when (failure) {
            is UserNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_USER_NOT_FOUND)
            }

            is UserEmailAlreadyExistsException -> {
                errorResponse(Response.Status.CONFLICT, MessageKeys.ERROR_USER_EMAIL_ALREADY_EXISTS)
            }

            is UserAdminConflictException -> {
                val key =
                    if (failure.reason == UserAdminConflictException.CANNOT_MODIFY_SELF) {
                        MessageKeys.ERROR_USER_CANNOT_MODIFY_SELF
                    } else {
                        MessageKeys.ERROR_USER_LAST_ADMIN_REQUIRED
                    }
                errorResponse(Response.Status.CONFLICT, key)
            }

            is InvalidUserEmailFormatException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_USER_INVALID_EMAIL_FORMAT)
            }

            is UserInvalidPasswordException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_AUTH_INVALID_PASSWORD)
            }

            is InvalidPaginationException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_ADMIN_INVALID_PAGINATION)
            }

            is UserInvalidAdminRequestException,
            is ConstraintViolationException,
            is JsonProcessingException,
            is IllegalArgumentException,
            -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_USER_INVALID_REQUEST)
            }

            else -> {
                HttpStatusErrorSupport.mapFrameworkError(
                    failure = failure,
                    badRequestKey = MessageKeys.ERROR_USER_INVALID_REQUEST,
                    notFoundKey = MessageKeys.ERROR_USER_NOT_FOUND,
                    fallback = {
                        log.errorf("User operation failed (exception=%s)", failure.javaClass.simpleName)
                        errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_USER_PROCESSING_FAILED)
                    },
                )
            }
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

    private fun requireActorId(): UUID {
        val subject = (identity.principal as? JWTCallerPrincipal)?.subject ?: throw UnauthorizedException()
        return runCatching { UUID.fromString(subject) }.getOrElse { throw UnauthorizedException() }
    }

    private companion object {
        val log: Logger = Logger.getLogger(UserResource::class.java)
    }
}
