package br.com.brunno.features.users.api.dto

import br.com.brunno.features.users.application.AdminUserRecord
import br.com.brunno.features.users.domain.User
import java.util.UUID

data class UserResponse(
    val id: UUID,
    val name: String,
    val email: String,
    val roles: List<String> = listOf("USER"),
    val enabled: Boolean = true,
    val hasCredentials: Boolean = false,
    val createdAt: String? = null,
    val lastLoginAt: String? = null,
) {
    companion object {
        fun from(
            user: User,
            hasCredentials: Boolean = false,
        ): UserResponse =
            UserResponse(
                id = user.id,
                name = user.name,
                email = user.email,
                roles = user.roles.map { it.name }.sorted(),
                enabled = user.enabled,
                hasCredentials = hasCredentials,
                createdAt = user.createdAt?.toString(),
                lastLoginAt = user.lastLoginAt?.toString(),
            )

        fun from(record: AdminUserRecord): UserResponse = from(record.user, record.hasCredentials)
    }
}
