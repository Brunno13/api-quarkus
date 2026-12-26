package br.com.brunno.features.users.application

import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/**
 * Guards avatar mutation endpoints before file bytes are read, PNG validation
 * runs, or S3 storage is contacted.
 */
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
@ApplicationScoped
class AvatarChangeRateLimitAdmissionService(
    private val limiter: AvatarChangeRateLimiter,
) {
    fun reserve(
        userId: UUID,
        verifiedClientIp: String,
    ) {
        val ip = verifiedClientIp.trim()
        require(ip.isNotEmpty() && ip.length <= MAX_CLIENT_IP_LENGTH) {
            "A verified client IP address is required"
        }
        val decision =
            runCatching { limiter.reserveAttempt(userId, ip) }
                .getOrElse { failure -> throw AvatarRateLimitUnavailableException(failure) }
        if (decision is AvatarChangeRateLimitDecision.Rejected) {
            throw AvatarRateLimitExceededException(decision.retryAfterSeconds)
        }
    }

    companion object {
        const val MAX_CLIENT_IP_LENGTH: Int = 64
    }
}
