package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import org.jboss.logging.Logger
import java.time.Clock

/**
 * Rotates a refresh session: the presented token is consumed and a fresh
 * opaque token plus a new access token bound to the same session are issued.
 *
 * Presentation of an already rotated (used) token, of a token of a revoked or
 * expired session is rejected with the same generic failure. Reuse revokes
 * the affected active session. Concurrent presentation of one token loses the atomic
 * rotation race and is rejected the same way, so a lost response requires a
 * new login.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class RefreshSessionUseCase(
    private val sessions: AuthSessionRepository,
    private val users: UserRepository,
    private val tokenIssuer: TokenIssuer,
    private val refreshTokenGenerator: RefreshTokenGenerator,
    private val sessionPolicy: SessionPolicy,
    private val clock: Clock,
) {
    fun execute(rawToken: String): AuthenticatedSession {
        val presentedHash = refreshTokenGenerator.hash(rawToken)
        val session = requireActiveSession(presentedHash)

        // Resolve the user before consuming the token: a deleted account must
        // not burn the session rotation.
        val user = users.findById(session.userId) ?: throw InvalidSessionException()
        return rotateSession(session, presentedHash, user)
    }

    // Unknown, revoked or expired tokens fail identically. A presented,
    // already-rotated token additionally revokes the session as containment.
    private fun requireActiveSession(presentedHash: String): AuthSession {
        val session = sessions.findByTokenHash(presentedHash)
        if (
            session == null ||
            session.status == AuthSessionStatus.REVOKED ||
            !session.isActiveAt(clock.instant())
        ) {
            throw InvalidSessionException()
        }
        if (presentedHash in session.usedTokenHashes) {
            revokeAsReuse(session)
            throw InvalidSessionException()
        }
        enforceCapacity(session)
        return session
    }

    private fun enforceCapacity(session: AuthSession) {
        // Keep every consumed hash for replay detection. End the chain instead of evicting history.
        if (session.usedTokenHashes.size >= MAX_ROTATIONS) {
            sessions.revokeIfActive(session.id, clock.instant())
            throw InvalidSessionException()
        }
    }

    private fun rotateSession(
        session: AuthSession,
        presentedHash: String,
        user: User,
    ): AuthenticatedSession {
        val now = clock.instant()
        val issued = refreshTokenGenerator.generate()
        val rotated =
            sessions.rotateCurrentTokenHash(
                sessionId = session.id,
                expectedCurrentHash = presentedHash,
                newTokenHash = issued.tokenHash,
                now = now,
                idleExpiresAt = now.plusSeconds(sessionPolicy.idleTtlSeconds),
            )
                ?: run {
                    // The atomic condition failed: the token was rotated or the
                    // session state changed concurrently. Treat as reuse.
                    sessions.findById(session.id)?.let(::revokeAsReuse)
                    throw InvalidSessionException()
                }

        val token = tokenIssuer.issue(user, rotated.id)
        return AuthenticatedSession(user, token, rotated, issued)
    }

    private fun revokeAsReuse(session: AuthSession) {
        if (sessions.revokeIfActive(session.id, clock.instant())) {
            log.warnf("Refresh token reuse detected; session %s revoked", session.id)
        }
    }

    private companion object {
        const val MAX_ROTATIONS = 10_000
        val log: Logger = Logger.getLogger(RefreshSessionUseCase::class.java)
    }
}
