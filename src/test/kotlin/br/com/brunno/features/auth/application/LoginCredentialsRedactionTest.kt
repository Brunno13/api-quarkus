package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.api.dto.LoginResponse
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LoginCredentialsRedactionTest {
    @Test
    fun `mock login results and nested user strings omit token and account data`() {
        val user = AuthenticatedUser(1L, "Test User", "private@example.test", setOf(UserRole.USER))
        val result = LoginResult("test-access-token", "Bearer", 900L, user)
        val response = LoginResponse.from(result)
        for (value in listOf(result, result.user, response, response.user)) {
            val rendered = value.toString()
            assertFalse(rendered.contains(result.accessToken))
            assertFalse(rendered.contains(user.email))
            assertFalse(rendered.contains(user.name))
            assertTrue(rendered.contains("[REDACTED]"))
        }
    }

    @Test
    fun `login request string does not reveal email or password`() {
        val email = "private@example.com"
        val password = "sensitive-password-2026"
        val rendered = LoginRequest(email, password).toString()

        assertFalse(rendered.contains(email))
        assertFalse(rendered.contains(password))
        assertTrue(rendered.contains("[REDACTED]"))
    }

    @Test
    fun `login command string does not reveal email or password`() {
        val email = "private@example.com"
        val password = "sensitive-password-2026"
        val rendered = LoginCommand(email, password).toString()

        assertFalse(rendered.contains(email))
        assertFalse(rendered.contains(password))
        assertTrue(rendered.contains("[REDACTED]"))
    }
}
