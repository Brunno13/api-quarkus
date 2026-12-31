package br.com.brunno.features.users.application

import java.time.Instant
import java.util.UUID

/**
 * Outbound port implemented by `features.auth.infrastructure` so `features.users`
 * never imports `features.auth` (`ARCH004` / `ARCH005`).
 */
interface UserCredentialAdminPort {
    fun hasCredentials(userId: UUID): Boolean

    fun hasCredentialsByUserIds(userIds: Set<UUID>): Set<UUID>

    fun validateInitialPassword(rawPassword: String)

    fun provisionInitialPassword(
        userId: UUID,
        rawPassword: String,
    )

    fun resetPassword(
        userId: UUID,
        rawPassword: String,
    )

    fun revokeAllSessions(userId: UUID)
}

/**
 * Transversal port consumed by `features.auth.application` to record
 * `lastLoginAt` without importing `features.users.infrastructure` (`ARCH005`).
 */
fun interface UserLoginTracker {
    fun recordLastLogin(
        userId: UUID,
        at: Instant,
    )
}
