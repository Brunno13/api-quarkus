package br.com.brunno.features.users.application

/** The supplied bytes are not a supported, valid avatar image within the limits. */
class InvalidAvatarException(
    reason: String,
) : RuntimeException("Invalid avatar image: $reason")

/** The supplied profile name is blank or exceeds the allowed length. */
class InvalidProfileNameException : RuntimeException("Invalid profile name")

/** The authenticated user does not exist. */
class ProfileUserNotFoundException : RuntimeException("Profile user not found")

/** The authenticated user has no avatar. */
class ProfileAvatarNotFoundException(
    cause: Throwable? = null,
) : RuntimeException("Profile avatar not found", cause)

/** The profile changed concurrently; the request must be retried. */
class ProfileConflictException : RuntimeException("Profile was modified concurrently")

/** The access token carries no usable subject identifier. */
class InvalidProfileAccessTokenException : RuntimeException("Invalid access token")

/** The authenticated user or origin exceeded the avatar mutation rate limit. */
class AvatarRateLimitExceededException(
    val retryAfterSeconds: Long,
) : RuntimeException("Too many avatar change attempts") {
    init {
        require(retryAfterSeconds > 0) { "retryAfterSeconds must be positive" }
    }
}

/** The avatar mutation rate limiter failed to evaluate admission (fail-closed). */
class AvatarRateLimitUnavailableException(
    cause: Throwable,
) : RuntimeException("Avatar rate-limit check failed", cause)
