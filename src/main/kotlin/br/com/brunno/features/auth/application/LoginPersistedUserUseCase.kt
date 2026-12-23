package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.users.domain.User
import io.quarkus.arc.profile.IfBuildProfile
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock

/** Production-only orchestration: never replaces the dev/test mock login. */
@ApplicationScoped
@IfBuildProfile("prod")
class LoginPersistedUserUseCase(
    private val authenticate: AuthenticatePersistedUserUseCase,
    private val tokenIssuer: TokenIssuer,
    private val sessions: AuthSessionRepository,
    private val refreshTokenGenerator: RefreshTokenGenerator,
    private val sessionPolicy: SessionPolicy,
    private val clock: Clock,
) {
    fun execute(
        email: String,
        rawPassword: String,
        userAgent: String? = null,
        ipAddress: String? = null,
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
                    absoluteExpiresAt = now.plusSeconds(sessionPolicy.absoluteTtlSeconds),
                    idleExpiresAt = now.plusSeconds(sessionPolicy.idleTtlSeconds),
                    userAgent = userAgent,
                    ipAddress = ipAddress,
                ),
            )
        val token = tokenIssuer.issue(user, session.id)
        return AuthenticatedSession(user, token, session, issuedRefreshToken)
    }
}
