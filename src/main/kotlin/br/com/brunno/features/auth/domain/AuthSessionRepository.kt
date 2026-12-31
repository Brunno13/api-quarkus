package br.com.brunno.features.auth.domain

import java.time.Instant
import java.util.UUID

/**
 * Persistence port for refresh sessions. Implementations must make
 * [rotateCurrentTokenHash] and [revokeIfActive] atomic per session document,
 * so concurrent requests cannot issue two tokens from the same state.
 */
interface AuthSessionRepository {
    fun create(session: AuthSession): AuthSession

    fun findById(id: UUID): AuthSession?

    /**
     * Lightweight lookup returning only ownership, status and expiration fields
     * (never loading token hash history). Used for per-request active-session checks.
     */
    fun findStateById(id: UUID): AuthSessionState? =
        findById(id)?.let {
            AuthSessionState(
                id = it.id,
                userId = it.userId,
                status = it.status,
                absoluteExpiresAt = it.absoluteExpiresAt,
                idleExpiresAt = it.idleExpiresAt,
                channel = it.channel,
            )
        }

    /** Finds active (non-revoked, non-expired at [now]) sessions owned by [userId], newest activity first. */
    fun findActiveByUserId(
        userId: UUID,
        now: Instant,
    ): List<AuthSession>

    /** Finds active sessions owned by [userId] bound to [channel], newest activity first. */
    fun findActiveByUserIdAndChannel(
        userId: UUID,
        channel: AuthSessionChannel,
        now: Instant,
    ): List<AuthSession> = findActiveByUserId(userId, now).filter { it.channel == channel }

    /** Finds the session whose current or already used hash matches [tokenHash]. */
    fun findByTokenHash(tokenHash: String): AuthSession?

    /**
     * Atomically replaces the current hash when the session is active, the
     * expected hash is still current and both deadlines are in the future at
     * [now]. The successor must be absent from history, with capacity for one
     * more entry. Time cannot regress and idle expiry must be strictly later
     * than rotation at millisecond precision. When [expectedChannel] is set,
     * only sessions belonging to that channel match. A miss alone never proves
     * replay. Returns the updated session, or null when the condition failed.
     */
    fun rotateCurrentTokenHash(
        sessionId: UUID,
        expectedCurrentHash: String,
        newTokenHash: String,
        now: Instant,
        idleExpiresAt: Instant,
        userAgent: String? = null,
        ipAddress: String? = null,
        expectedChannel: AuthSessionChannel? = null,
        maxRotations: Int = AuthSession.MAX_ROTATIONS,
    ): AuthSession?

    /** Atomically revokes an active session. Returns true when this call revoked it. */
    fun revokeIfActive(
        sessionId: UUID,
        now: Instant,
    ): Boolean

    /**
     * Revokes active sessions owned by [userId], optionally preserving [excludeSessionId].
     * Returns the number of sessions transitioned to REVOKED.
     */
    fun revokeActiveByUserId(
        userId: UUID,
        excludeSessionId: UUID?,
        now: Instant,
    ): Long

    /** Counts active sessions grouped by channel at [now] (legacy missing channel counts as MOBILE). */
    fun countActiveByChannel(now: Instant): Map<AuthSessionChannel, Long> =
        mapOf(
            AuthSessionChannel.MOBILE to 0L,
            AuthSessionChannel.WEB to 0L,
        )
}
