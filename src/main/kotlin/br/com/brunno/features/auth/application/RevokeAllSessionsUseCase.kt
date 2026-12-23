package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Revokes active sessions owned by the authenticated user. By default the
 * caller's current session is preserved; setting [includeCurrent] to true
 * performs a global logout.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class RevokeAllSessionsUseCase(
    private val sessions: AuthSessionRepository,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        currentSessionId: UUID,
        includeCurrent: Boolean,
    ) {
        val now = clock.instant()
        sessions
            .findById(currentSessionId)
            ?.takeIf { it.userId == userId && it.isActiveAt(now) }
            ?: throw SessionNotFoundException()

        val excluded = if (includeCurrent) null else currentSessionId
        sessions.revokeActiveByUserId(userId, excluded, now)
    }
}
