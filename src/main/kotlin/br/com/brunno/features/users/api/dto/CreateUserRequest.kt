package br.com.brunno.features.users.api.dto

import br.com.brunno.features.users.application.CreateUserCommand
import br.com.brunno.features.users.domain.UserInvalidAdminRequestException
import br.com.brunno.features.users.domain.UserRole
import jakarta.validation.constraints.NotBlank

data class CreateUserRequest(
    @field:NotBlank
    val name: String,
    @field:NotBlank
    val email: String,
    val roles: Set<String?>? = null,
    val initialPassword: String? = null,
) {
    fun toCommand(): CreateUserCommand =
        CreateUserCommand(
            name = name,
            email = email,
            roles = roles?.let(::parseUserRoles),
            initialPassword = initialPassword,
        )

    override fun toString(): String = "CreateUserRequest(name=[REDACTED], email=[REDACTED], password=[REDACTED])"
}

data class UpdateUserRequest(
    @field:NotBlank
    val name: String = "",
    @field:NotBlank
    val email: String = "",
    val roles: Set<String?>? = null,
) {
    fun parseRoles(): Set<UserRole> {
        val raw = roles ?: throw UserInvalidAdminRequestException("roles is required")
        return parseUserRoles(raw)
    }

    override fun toString(): String = "UpdateUserRequest(name=[REDACTED], email=[REDACTED])"
}

data class UpdateUserStatusRequest(
    val enabled: Boolean? = null,
)

data class ResetUserPasswordRequest(
    val password: String? = null,
) {
    override fun toString(): String = "ResetUserPasswordRequest(password=[REDACTED])"
}

internal fun parseUserRoles(rawRoles: Set<String?>): Set<UserRole> {
    if (rawRoles.isEmpty()) {
        throw UserInvalidAdminRequestException("At least one role is required")
    }
    return rawRoles
        .map { value ->
            val parsed =
                value
                    ?.trim()
                    ?.uppercase()
                    ?.let { runCatching { UserRole.valueOf(it) }.getOrNull() }
            parsed ?: throw UserInvalidAdminRequestException("Invalid user role")
        }.toSet()
}
