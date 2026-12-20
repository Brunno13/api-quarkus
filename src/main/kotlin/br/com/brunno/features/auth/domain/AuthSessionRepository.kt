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

    /** Finds the session whose current or already used hash matches [tokenHash]. */
    fun findByTokenHash(tokenHash: String): AuthSession?

    /**
     * Atomically replaces the current hash when the session is active, the
     * expected hash is still current and both deadlines are in the future at
     * [now]. The successor must be absent from history, with capacity for one
     * more entry. Time cannot regress and idle expiry must be strictly later
     * than rotation at millisecond precision. A miss alone never proves replay.
     * Returns the updated session, or null when the condition failed.
     */
    fun rotateCurrentTokenHash(
        sessionId: UUID,
        expectedCurrentHash: String,
        newTokenHash: String,
        now: Instant,
        idleExpiresAt: Instant,
    ): AuthSession?

    /** Atomically revokes an active session. Returns true when this call revoked it. */
    fun revokeIfActive(
        sessionId: UUID,
        now: Instant,
    ): Boolean
}
