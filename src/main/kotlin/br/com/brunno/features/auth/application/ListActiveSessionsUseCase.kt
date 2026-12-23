package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Lists active sessions belonging to the authenticated user, requiring the
 * caller's current session to still be active.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class ListActiveSessionsUseCase(
    private val sessions: AuthSessionRepository,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        currentSessionId: UUID,
    ): List<AuthSession> {
        val now = clock.instant()
        sessions
            .findById(currentSessionId)
            ?.takeIf { it.userId == userId && it.isActiveAt(now) }
            ?: throw SessionNotFoundException()

        return sessions
            .findActiveByUserId(userId, now)
            .sortedWith(
                compareByDescending<AuthSession> { it.lastUsedAt }
                    .thenByDescending { it.createdAt }
                    .thenBy { it.id },
            )
    }
}
