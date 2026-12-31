package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import java.time.Instant
import java.util.UUID

/**
 * Channel-scoped authentication settings shared across login and refresh use cases (AQK-31).
 */
data class AuthChannelConfig(
    val channel: AuthSessionChannel,
    val sessionPolicy: SessionPolicy,
    val accessTokenTtlSeconds: Long? = null,
    val maxRotations: Int = AuthSession.MAX_ROTATIONS,
    val maxActiveSessions: Int? = null,
) {
    init {
        require(maxRotations in 1..AuthSession.MAX_ROTATIONS) {
            "Rotation capacity must be between 1 and ${AuthSession.MAX_ROTATIONS}"
        }
        if (maxActiveSessions != null) {
            require(maxActiveSessions >= 1) {
                "Max active sessions must be positive"
            }
        }
    }

    companion object {
        fun mobile(sessionPolicy: SessionPolicy): AuthChannelConfig =
            AuthChannelConfig(
                channel = AuthSessionChannel.MOBILE,
                sessionPolicy = sessionPolicy,
            )
    }
}

/** Optional client metadata captured on login and refresh requests. */
data class ClientRequestMetadata(
    val userAgent: String? = null,
    val ipAddress: String? = null,
)

/**
 * Runs [block] and performs best-effort compensating revocation of [sessionId]
 * if [block] fails. Any storage failure during cleanup is attached as suppressed
 * so the primary failure is never masked.
 */
internal inline fun <T> AuthSessionRepository.withCompensatingRevocation(
    sessionId: UUID,
    nowProvider: () -> Instant,
    block: () -> T,
): T {
    val result = runCatching(block)
    result.exceptionOrNull()?.let { primaryFailure ->
        runCatching { revokeIfActive(sessionId, nowProvider()) }
            .onFailure { cleanupFailure -> primaryFailure.addSuppressed(cleanupFailure) }
        throw primaryFailure
    }
    return result.getOrThrow()
}
