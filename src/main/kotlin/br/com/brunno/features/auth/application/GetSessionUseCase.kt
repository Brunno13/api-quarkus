package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/**
 * Restores the identity behind an authenticated session: the session must
 * exist, belong to the authenticated user and still be active. Used by
 * clients to confirm identity after an app restart.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class GetSessionUseCase(
    private val sessions: AuthSessionRepository,
    private val users: UserRepository,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        sessionId: UUID,
    ): CurrentSession {
        val session =
            sessions
                .findById(sessionId)
                ?.takeIf { it.userId == userId }
                ?.takeIf { it.isActiveAt(clock.instant()) }
                ?: throw SessionNotFoundException()

        val user = users.findById(userId) ?: throw SessionNotFoundException()
        return CurrentSession(user, session)
    }
}
