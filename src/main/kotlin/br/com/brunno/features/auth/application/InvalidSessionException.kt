package br.com.brunno.features.auth.application

/**
 * Generic session rejection. The HTTP contract must not reveal which concrete
 * condition (unknown, reused, revoked or expired token) caused the rejection.
 */
class InvalidSessionException(
    val reason: String = DEFAULT_REASON,
) : RuntimeException(reason) {
    companion object {
        const val DEFAULT_REASON = "Invalid refresh token"
    }
}
