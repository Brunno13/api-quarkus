package br.com.brunno.features.users.domain

import java.time.Instant
import java.util.UUID

data class User(
    val id: UUID,
    val name: String,
    val email: String,
    val roles: Set<UserRole> = setOf(UserRole.USER),
    val avatar: UserAvatar? = null,
    val enabled: Boolean = true,
    val createdAt: Instant? = null,
    val lastLoginAt: Instant? = null,
)
