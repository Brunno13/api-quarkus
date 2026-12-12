package br.com.brunno.features.auth.application

import br.com.brunno.features.users.domain.UserRole

data class LoginResult(
    val accessToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val user: AuthenticatedUser,
) {
    override fun toString(): String = "LoginResult(accessToken=[REDACTED], user=[REDACTED])"
}

data class AuthenticatedUser(
    val id: Long,
    val name: String,
    val email: String,
    val roles: Set<UserRole>,
) {
    override fun toString(): String = "AuthenticatedUser([REDACTED])"
}
