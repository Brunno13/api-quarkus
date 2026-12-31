package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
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
class GetSessionUseCase
    @Inject
    constructor(
        private val sessions: AuthSessionRepository,
        private val users: UserRepository,
        private val clock: Clock,
        private val sessionPolicy: SessionPolicy,
        private val webAuthPolicy: WebAuthPolicy,
    ) {
        constructor(
            sessions: AuthSessionRepository,
            users: UserRepository,
            clock: Clock,
        ) : this(
            sessions = sessions,
            users = users,
            clock = clock,
            sessionPolicy =
                SessionPolicy(
                    SessionPolicy.DEFAULT_ABSOLUTE_TTL_SECONDS,
                    SessionPolicy.DEFAULT_IDLE_TTL_SECONDS,
                ),
            webAuthPolicy = WebAuthPolicy.DEFAULT,
        )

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

            val user = users.findById(userId)?.takeIf { it.enabled } ?: throw SessionNotFoundException()
            val idleTimeoutSeconds =
                when (session.channel) {
                    AuthSessionChannel.MOBILE -> sessionPolicy.idleTtlSeconds
                    AuthSessionChannel.WEB -> webAuthPolicy.sessionPolicy.idleTtlSeconds
                }
            return CurrentSession(user, session, idleTimeoutSeconds)
        }
    }
