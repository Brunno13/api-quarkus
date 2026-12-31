package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.profile.IfBuildProfile
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Changes the password of the authenticated user after rate-limit admission
 * and current-password verification. On success, all other active sessions are
 * revoked while keeping the current session active.
 */
@ApplicationScoped
@IfBuildProfile("prod")
class ChangePasswordUseCase(
    private val sessions: AuthSessionRepository,
    private val users: UserRepository,
    private val credentials: UserCredentialRepository,
    private val passwordHasher: PasswordHasher,
    private val admissionService: LoginRateLimitAdmissionService,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        currentSessionId: UUID,
        currentPassword: String,
        newPassword: String,
        verifiedClientIp: String,
    ) {
        val user = requireActiveUser(userId, currentSessionId)
        val newHash = prepareNewHash(currentPassword, newPassword)

        // Reserve rate-limit capacity before BCrypt verify to block brute-force attempts
        // against the current password using a stolen access token.
        admissionService.reserve(user.email, verifiedClientIp)

        val credential = requireCredential(userId)
        if (!passwordHasher.verify(currentPassword, credential.passwordHash)) {
            throw InvalidCredentialsException()
        }

        if (!credentials.updatePasswordHash(userId, newHash)) {
            throw SessionNotFoundException()
        }
        sessions.revokeActiveByUserId(userId, excludeSessionId = currentSessionId, now = clock.instant())
    }

    private fun prepareNewHash(
        currentPassword: String,
        newPassword: String,
    ): String {
        if (newPassword == currentPassword) {
            throw InvalidInitialPasswordException()
        }
        return passwordHasher.hashInitialPassword(newPassword)
    }

    private fun requireActiveUser(
        userId: UUID,
        currentSessionId: UUID,
    ): User {
        val now = clock.instant()
        sessions
            .findById(currentSessionId)
            ?.takeIf { it.userId == userId && it.isActiveAt(now) }
            ?: throw SessionNotFoundException()
        return users.findById(userId)?.takeIf { it.enabled } ?: throw SessionNotFoundException()
    }

    private fun requireCredential(userId: UUID) = credentials.findByUserId(userId) ?: throw SessionNotFoundException()
}
