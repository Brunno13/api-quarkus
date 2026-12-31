package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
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
 * expired session, or of a token belonging to a different client channel is
 * rejected with the same generic failure. Reuse on the matching channel revokes
 * the affected active session. Concurrent presentation of one token loses the
 * atomic rotation race and is rejected the same way, so a lost response
 * requires a new login.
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
    fun execute(
        rawToken: String,
        userAgent: String? = null,
        ipAddress: String? = null,
    ): AuthenticatedSession =
        executeForChannel(
            rawToken = rawToken,
            channelConfig = AuthChannelConfig.mobile(sessionPolicy),
            client = ClientRequestMetadata(userAgent = userAgent, ipAddress = ipAddress),
        )

    fun executeForChannel(
        rawToken: String,
        channelConfig: AuthChannelConfig,
        client: ClientRequestMetadata = ClientRequestMetadata(),
    ): AuthenticatedSession {
        val presentedHash = refreshTokenGenerator.hash(rawToken)
        val session = requireActiveSession(presentedHash, channelConfig.channel, channelConfig.maxRotations)

        // Resolve the user before consuming the token: a deleted or disabled account
        // must not burn the session rotation or receive fresh tokens.
        val user = users.findById(session.userId) ?: throw InvalidSessionException()
        if (!user.enabled) throw InvalidSessionException()
        return rotateSession(
            session = session,
            presentedHash = presentedHash,
            user = user,
            channelConfig = channelConfig,
            client = client,
        )
    }

    // Unknown, revoked, cross-channel or expired tokens fail identically. A
    // presented, already-rotated token on the matching channel additionally
    // revokes the session as containment.
    private fun requireActiveSession(
        presentedHash: String,
        expectedChannel: AuthSessionChannel,
        maxRotations: Int,
    ): AuthSession {
        val session = sessions.findByTokenHash(presentedHash)
        if (!isUsableForChannel(session, expectedChannel)) {
            throw InvalidSessionException()
        }
        if (presentedHash in session!!.usedTokenHashes) {
            revokeAsReuse(session)
            throw InvalidSessionException()
        }
        enforceCapacity(session, maxRotations)
        return session
    }

    private fun isUsableForChannel(
        session: AuthSession?,
        expectedChannel: AuthSessionChannel,
    ): Boolean =
        session != null &&
            session.channel == expectedChannel &&
            session.status != AuthSessionStatus.REVOKED &&
            session.isActiveAt(clock.instant())

    private fun enforceCapacity(
        session: AuthSession,
        maxRotations: Int,
    ) {
        // Keep every consumed hash for replay detection. End the chain instead of evicting history.
        if (session.usedTokenHashes.size >= maxRotations) {
            sessions.revokeIfActive(session.id, clock.instant())
            throw InvalidSessionException()
        }
    }

    private fun rotateSession(
        session: AuthSession,
        presentedHash: String,
        user: User,
        channelConfig: AuthChannelConfig,
        client: ClientRequestMetadata,
    ): AuthenticatedSession {
        val now = clock.instant()
        val issued = refreshTokenGenerator.generate()
        val rotated =
            sessions.rotateCurrentTokenHash(
                sessionId = session.id,
                expectedCurrentHash = presentedHash,
                newTokenHash = issued.tokenHash,
                now = now,
                idleExpiresAt = now.plusSeconds(channelConfig.sessionPolicy.idleTtlSeconds),
                userAgent = client.userAgent,
                ipAddress = client.ipAddress,
                expectedChannel = channelConfig.channel,
                maxRotations = channelConfig.maxRotations,
            )
                ?: rejectMiss(session, presentedHash, channelConfig.channel)

        // A failed issuer must never restore the already consumed credential.
        return sessions.withCompensatingRevocation(rotated.id, clock::instant) {
            val ttl = channelConfig.accessTokenTtlSeconds
            val token =
                if (ttl != null) {
                    tokenIssuer.issue(user, rotated.id, ttl)
                } else {
                    tokenIssuer.issue(user, rotated.id)
                }
            AuthenticatedSession(user, token, rotated, issued)
        }
    }

    private fun rejectMiss(
        original: AuthSession,
        presentedHash: String,
        expectedChannel: AuthSessionChannel,
    ): Nothing {
        val latest = sessions.findById(original.id)
        if (isReusedOnChannel(latest, presentedHash, expectedChannel)) {
            revokeAsReuse(latest!!)
        }
        throw InvalidSessionException()
    }

    private fun isReusedOnChannel(
        latest: AuthSession?,
        presentedHash: String,
        expectedChannel: AuthSessionChannel,
    ): Boolean =
        latest != null &&
            latest.channel == expectedChannel &&
            presentedHash in latest.usedTokenHashes &&
            latest.isActiveAt(clock.instant())

    private fun revokeAsReuse(session: AuthSession) {
        if (sessions.revokeIfActive(session.id, clock.instant())) {
            log.warnf("Refresh token reuse detected; session %s revoked", session.id)
        }
    }

    private companion object {
        val log: Logger = Logger.getLogger(RefreshSessionUseCase::class.java)
    }
}
