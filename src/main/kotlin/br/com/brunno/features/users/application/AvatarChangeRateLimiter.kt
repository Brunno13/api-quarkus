package br.com.brunno.features.users.application

import java.util.UUID

/**
 * Fixed-window quota for avatar mutations (uploads and removals).
 * Defaults are configured in production to preserve normal app usage while
 * bounding repeated PNG inspection and S3 write/delete cost.
 */
data class AvatarChangeRateLimitQuota(
    val maxAttempts: Int,
    val windowSeconds: Long,
) {
    init {
        require(maxAttempts > 0) { "Avatar rate-limit maxAttempts must be positive" }
        require(windowSeconds in MIN_WINDOW_SECONDS..MAX_WINDOW_SECONDS) {
            "Avatar rate-limit windowSeconds must be between $MIN_WINDOW_SECONDS and $MAX_WINDOW_SECONDS"
        }
    }

    companion object {
        const val MIN_WINDOW_SECONDS: Long = 1L
        const val MAX_WINDOW_SECONDS: Long = 86_400L
    }
}

data class AvatarChangeRateLimitPolicy(
    val perUser: AvatarChangeRateLimitQuota =
        AvatarChangeRateLimitQuota(
            maxAttempts = DEFAULT_USER_MAX_ATTEMPTS,
            windowSeconds = DEFAULT_WINDOW_SECONDS,
        ),
    val perOrigin: AvatarChangeRateLimitQuota =
        AvatarChangeRateLimitQuota(
            maxAttempts = DEFAULT_ORIGIN_MAX_ATTEMPTS,
            windowSeconds = DEFAULT_WINDOW_SECONDS,
        ),
) {
    companion object {
        const val DEFAULT_USER_MAX_ATTEMPTS: Int = 10
        const val DEFAULT_ORIGIN_MAX_ATTEMPTS: Int = 40
        const val DEFAULT_WINDOW_SECONDS: Long = 900L
    }
}

sealed interface AvatarChangeRateLimitDecision {
    data object Allowed : AvatarChangeRateLimitDecision

    data class Rejected(
        val retryAfterSeconds: Long,
    ) : AvatarChangeRateLimitDecision {
        init {
            require(retryAfterSeconds > 0) { "retryAfterSeconds must be positive" }
        }
    }
}

/**
 * Admission port for avatar mutations (PUT/DELETE /profile/me/avatar).
 * Implementations in production must be shared across replicas and fail closed
 * on persistence or configuration errors.
 */
interface AvatarChangeRateLimiter {
    fun reserveAttempt(
        userId: UUID,
        clientIp: String,
    ): AvatarChangeRateLimitDecision
}
