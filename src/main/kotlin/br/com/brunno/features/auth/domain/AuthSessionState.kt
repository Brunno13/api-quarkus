package br.com.brunno.features.auth.domain

import java.time.Instant
import java.util.UUID

/**
 * Lightweight projection of a persisted refresh session used to validate
 * incoming access tokens without loading token hash history.
 */
data class AuthSessionState(
    val id: UUID,
    val userId: UUID,
    val status: AuthSessionStatus,
    val absoluteExpiresAt: Instant,
    val idleExpiresAt: Instant,
    val channel: AuthSessionChannel = AuthSessionChannel.MOBILE,
) {
    /** True while the session may authorize protected requests at [now]. */
    fun isActiveAt(now: Instant): Boolean =
        status == AuthSessionStatus.ACTIVE &&
            now.isBefore(minOf(idleExpiresAt, absoluteExpiresAt))
}
