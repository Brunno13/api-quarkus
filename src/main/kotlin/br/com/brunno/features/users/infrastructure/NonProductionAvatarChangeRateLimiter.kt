package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import io.quarkus.arc.DefaultBean
import io.quarkus.arc.profile.UnlessBuildProfile
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/**
 * Allow-all fallback for non-production profiles (dev/test) so profile tests
 * that do not exercise rate limiting keep working without MongoDB or HMAC
 * secrets. Excluded from the prod build profile.
 */
@DefaultBean
@UnlessBuildProfile("prod")
@ApplicationScoped
class NonProductionAvatarChangeRateLimiter : AvatarChangeRateLimiter {
    override fun reserveAttempt(
        userId: UUID,
        clientIp: String,
    ): AvatarChangeRateLimitDecision = AvatarChangeRateLimitDecision.Allowed
}
