package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Revokes the current session of the authenticated user. Idempotent: an
 * already revoked session is accepted, so clients can retry a lost response.
 * A session that does not exist or belongs to another user is not revealed.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class LogoutSessionUseCase(
    private val sessions: AuthSessionRepository,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        sessionId: UUID,
    ) {
        val session =
            sessions.findById(sessionId)?.takeIf { it.userId == userId }
                ?: throw SessionNotFoundException()

        sessions.revokeIfActive(session.id, clock.instant())
    }
}
