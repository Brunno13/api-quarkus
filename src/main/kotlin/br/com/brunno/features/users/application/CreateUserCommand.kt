package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.UserRole

data class CreateUserCommand(
    val name: String,
    val email: String,
    val roles: Set<UserRole>? = null,
    val initialPassword: String? = null,
) {
    override fun toString(): String = "CreateUserCommand(name=[REDACTED], email=[REDACTED], initialPassword=[REDACTED])"
}
