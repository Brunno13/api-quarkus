package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.users.application.UserLoginTracker
import br.com.brunno.features.users.domain.User
import io.quarkus.arc.profile.IfBuildProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import jakarta.inject.Inject
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Production-only orchestration: never replaces the dev/test mock login. */
@ApplicationScoped
@IfBuildProfile("prod")
class LoginPersistedUserUseCase internal constructor(
    private val authenticate: AuthenticatePersistedUserUseCase,
    private val tokenIssuer: TokenIssuer,
    private val sessions: AuthSessionRepository,
    private val refreshTokenGenerator: RefreshTokenGenerator,
    private val sessionPolicy: SessionPolicy,
    private val clock: Clock,
    private val loginTracker: UserLoginTracker?,
) {
    @Inject
    constructor(
        authenticate: AuthenticatePersistedUserUseCase,
        tokenIssuer: TokenIssuer,
        sessions: AuthSessionRepository,
        refreshTokenGenerator: RefreshTokenGenerator,
        sessionPolicy: SessionPolicy,
        clock: Clock,
        loginTrackerInstance: Instance<UserLoginTracker>,
    ) : this(
        authenticate = authenticate,
        tokenIssuer = tokenIssuer,
        sessions = sessions,
        refreshTokenGenerator = refreshTokenGenerator,
        sessionPolicy = sessionPolicy,
        clock = clock,
        loginTracker = if (loginTrackerInstance.isResolvable) loginTrackerInstance.get() else null,
    )

    constructor(
        authenticate: AuthenticatePersistedUserUseCase,
        tokenIssuer: TokenIssuer,
        sessions: AuthSessionRepository,
        refreshTokenGenerator: RefreshTokenGenerator,
        sessionPolicy: SessionPolicy,
        clock: Clock,
    ) : this(authenticate, tokenIssuer, sessions, refreshTokenGenerator, sessionPolicy, clock, null)

    fun execute(
        email: String,
        rawPassword: String,
        userAgent: String? = null,
        ipAddress: String? = null,
    ): AuthenticatedSession =
        executeForChannel(
            email = email,
            rawPassword = rawPassword,
            channelConfig = AuthChannelConfig.mobile(sessionPolicy),
            client = ClientRequestMetadata(userAgent = userAgent, ipAddress = ipAddress),
        )

    fun executeForChannel(
        email: String,
        rawPassword: String,
        channelConfig: AuthChannelConfig,
        client: ClientRequestMetadata = ClientRequestMetadata(),
    ): AuthenticatedSession {
        val user = authenticate.execute(email, rawPassword)
        val issuedRefreshToken = refreshTokenGenerator.generate()
        val now = clock.instant()
        val session =
            sessions.create(
                AuthSession.open(
                    userId = user.id,
                    currentTokenHash = issuedRefreshToken.tokenHash,
                    now = now,
                    absoluteExpiresAt = now.plusSeconds(channelConfig.sessionPolicy.absoluteTtlSeconds),
                    idleExpiresAt = now.plusSeconds(channelConfig.sessionPolicy.idleTtlSeconds),
                    userAgent = client.userAgent,
                    ipAddress = client.ipAddress,
                    channel = channelConfig.channel,
                ),
            )
        // Never leave an orphaned active session if JWT signing, eviction or post-create re-check fails.
        return sessions.withCompensatingRevocation(session.id, clock::instant) {
            val latest = authenticate.findFreshUser(user.id)
            if (latest == null || !latest.enabled || latest.roles != user.roles) {
                throw InvalidCredentialsException()
            }
            val token = issueToken(latest, session.id, channelConfig.accessTokenTtlSeconds)
            channelConfig.maxActiveSessions?.let { limit ->
                evictExcessSessions(latest.id, channelConfig.channel, session.id, limit, clock.instant())
            }
            // Audit metadata update is best-effort and never blocks an already signed session.
            runCatching { loginTracker?.recordLastLogin(latest.id, now) }
            AuthenticatedSession(latest, token, session, issuedRefreshToken)
        }
    }

    private fun issueToken(
        user: User,
        sessionId: UUID,
        accessTokenTtlSeconds: Long?,
    ): IssuedAccessToken =
        if (accessTokenTtlSeconds != null) {
            tokenIssuer.issue(user, sessionId, accessTokenTtlSeconds)
        } else {
            tokenIssuer.issue(user, sessionId)
        }

    private fun evictExcessSessions(
        userId: UUID,
        channel: AuthSessionChannel,
        keepSessionId: UUID,
        maxActiveSessions: Int,
        now: Instant,
    ) {
        val active =
            sessions
                .findActiveByUserIdAndChannel(userId, channel, now)
                .sortedWith(
                    compareByDescending<AuthSession> { it.id == keepSessionId }
                        .thenByDescending { it.lastUsedAt }
                        .thenByDescending { it.createdAt }
                        .thenByDescending { it.id },
                )
        active.drop(maxActiveSessions).forEach { excess ->
            sessions.revokeIfActive(excess.id, now)
        }
    }
}
