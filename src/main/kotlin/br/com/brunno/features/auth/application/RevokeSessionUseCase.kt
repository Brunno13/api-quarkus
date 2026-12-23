package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Revokes a single session owned by the authenticated user (including the
 * caller's own session). Idempotent for already-revoked sessions owned by the
 * same user; returns not-found for unknown or third-party sessions.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class RevokeSessionUseCase(
    private val sessions: AuthSessionRepository,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        currentSessionId: UUID,
        targetSessionId: UUID,
    ) {
        val now = clock.instant()
        if (targetSessionId == currentSessionId) {
            // Self-revocation is idempotent so retries after a lost response still return 204.
            val current = requireOwned(userId, currentSessionId)
            sessions.revokeIfActive(current.id, now)
            return
        }

        sessions
            .findById(currentSessionId)
            ?.takeIf { it.userId == userId && it.isActiveAt(now) }
            ?: throw SessionNotFoundException()

        val target = requireOwned(userId, targetSessionId)
        sessions.revokeIfActive(target.id, now)
    }

    private fun requireOwned(
        userId: UUID,
        sessionId: UUID,
    ) = sessions.findById(sessionId)?.takeIf { it.userId == userId } ?: throw SessionNotFoundException()
}
