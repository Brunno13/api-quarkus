package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import org.jboss.logging.Logger
import java.time.Clock
import java.util.UUID

/**
 * Revokes a WEB session via verified Bearer token and/or HttpOnly refresh
 * cookie (AQK-31). Enforces strict channel isolation so MOBILE sessions can
 * never be revoked through `/auth/web/logout`.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class LogoutWebSessionUseCase(
    private val sessions: AuthSessionRepository,
    private val refreshTokenGenerator: RefreshTokenGenerator,
    private val clock: Clock,
) {
    fun execute(
        bearerIds: Pair<UUID, UUID>?,
        cookieToken: String?,
    ) {
        if (bearerIds != null) {
            revokeWithBearer(bearerIds.first, bearerIds.second, cookieToken)
        } else if (cookieToken != null) {
            revokeWithCookieOnly(cookieToken)
        }
    }

    private fun revokeWithBearer(
        userId: UUID,
        sessionId: UUID,
        cookieToken: String?,
    ) {
        val bearerSession = sessions.findById(sessionId)
        if (bearerSession != null && !isOwnedWebSession(bearerSession, userId)) {
            throw InvalidSessionException()
        }
        val cookieSession =
            cookieToken?.let { token ->
                sessions.findByTokenHash(refreshTokenGenerator.hash(token))
            }
        if (cookieSession != null) {
            if (!isOwnedWebSession(cookieSession, userId) || cookieSession.id != sessionId) {
                throw InvalidSessionException()
            }
        }
        val targetId = bearerSession?.id ?: cookieSession?.id
        if (targetId != null) {
            sessions.revokeIfActive(targetId, clock.instant())
        }
    }

    private fun isOwnedWebSession(
        session: AuthSession,
        userId: UUID,
    ): Boolean = session.userId == userId && session.channel == AuthSessionChannel.WEB

    private fun revokeWithCookieOnly(cookieToken: String) {
        val presentedHash = refreshTokenGenerator.hash(cookieToken)
        val cookieSession = sessions.findByTokenHash(presentedHash) ?: return
        if (cookieSession.channel != AuthSessionChannel.WEB) {
            throw InvalidSessionException()
        }
        val now = clock.instant()
        val reused = presentedHash in cookieSession.usedTokenHashes && cookieSession.isActiveAt(now)
        if (sessions.revokeIfActive(cookieSession.id, now) && reused) {
            log.warnf("Refresh token reuse detected on web logout; session %s revoked", cookieSession.id)
        }
    }

    private companion object {
        val log: Logger = Logger.getLogger(LogoutWebSessionUseCase::class.java)
    }
}
