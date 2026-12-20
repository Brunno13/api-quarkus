package br.com.brunno.features.auth.domain

import java.time.Instant
import java.util.UUID

/** Lifecycle of a persisted refresh session. */
enum class AuthSessionStatus {
    ACTIVE,
    REVOKED,
}

/**
 * A refresh session owned by exactly one user.
 *
 * Only hashes of refresh tokens are stored; the raw token is returned to the
 * client once and never persisted. Rotation moves the previous hash into
 * [usedTokenHashes], so a later presentation of the old token is detectable
 * as reuse. The effective lifetime ends at the earlier of [idleExpiresAt]
 * (sliding, refreshed on rotation) and [absoluteExpiresAt] (never extended).
 */
class AuthSession(
    val id: UUID,
    val userId: UUID,
    val status: AuthSessionStatus,
    val currentTokenHash: String,
    val usedTokenHashes: Set<String>,
    val createdAt: Instant,
    val lastUsedAt: Instant,
    val absoluteExpiresAt: Instant,
    val idleExpiresAt: Instant,
    val revokedAt: Instant?,
) {
    init {
        require(HASH_PATTERN.matches(currentTokenHash)) {
            "Current token hash must be lowercase SHA-256 hex"
        }
        require(usedTokenHashes.all(HASH_PATTERN::matches)) {
            "Used token hashes must be lowercase SHA-256 hex"
        }
        require(currentTokenHash !in usedTokenHashes) {
            "Current token hash must not already be used"
        }
        require(!createdAt.isAfter(lastUsedAt)) {
            "A session cannot be used before creation"
        }
        require(lastUsedAt.isBefore(absoluteExpiresAt)) {
            "Absolute expiration must follow the last use instant"
        }
        require((status == AuthSessionStatus.REVOKED) == (revokedAt != null)) {
            "Revoked status requires a revocation instant and vice versa"
        }
    }

    val refreshExpiresAt: Instant
        get() = minOf(idleExpiresAt, absoluteExpiresAt)

    /** True while the session may issue new tokens at [now]. */
    fun isActiveAt(now: Instant): Boolean = status == AuthSessionStatus.ACTIVE && now.isBefore(refreshExpiresAt)

    /** Returns a copy rotated to [newTokenHash] with the idle deadline refreshed. */
    fun rotated(
        newTokenHash: String,
        now: Instant,
        idleExpiresAt: Instant,
    ): AuthSession {
        require(HASH_PATTERN.matches(newTokenHash)) {
            "Current token hash must be lowercase SHA-256 hex"
        }
        require(newTokenHash != currentTokenHash) {
            "Rotation requires a fresh token hash"
        }
        require(!now.isBefore(lastUsedAt)) {
            "Rotation cannot move the last use instant backwards"
        }
        require(!idleExpiresAt.isBefore(now)) {
            "Idle expiration must follow the rotation instant"
        }
        return AuthSession(
            id = id,
            userId = userId,
            status = status,
            currentTokenHash = newTokenHash,
            usedTokenHashes = usedTokenHashes + currentTokenHash,
            createdAt = createdAt,
            lastUsedAt = now,
            absoluteExpiresAt = absoluteExpiresAt,
            idleExpiresAt = idleExpiresAt,
            revokedAt = revokedAt,
        )
    }

    /** Returns a copy revoked at [now]; an already revoked session is returned unchanged. */
    fun revoked(now: Instant): AuthSession {
        if (status == AuthSessionStatus.REVOKED) return this
        require(!now.isBefore(createdAt)) {
            "Revocation cannot predate session creation"
        }
        return AuthSession(
            id = id,
            userId = userId,
            status = AuthSessionStatus.REVOKED,
            currentTokenHash = currentTokenHash,
            usedTokenHashes = usedTokenHashes,
            createdAt = createdAt,
            lastUsedAt = lastUsedAt,
            absoluteExpiresAt = absoluteExpiresAt,
            idleExpiresAt = idleExpiresAt,
            revokedAt = now,
        )
    }

    override fun toString(): String =
        "AuthSession(id=$id, userId=$userId, status=$status, " +
            "createdAt=$createdAt, lastUsedAt=$lastUsedAt, " +
            "absoluteExpiresAt=$absoluteExpiresAt, idleExpiresAt=$idleExpiresAt)"

    companion object {
        private val HASH_PATTERN = Regex("[0-9a-f]{64}")

        /** Opens a new session with explicit absolute and idle deadlines. */
        fun open(
            userId: UUID,
            currentTokenHash: String,
            now: Instant,
            absoluteExpiresAt: Instant,
            idleExpiresAt: Instant,
        ): AuthSession =
            AuthSession(
                id = UUID.randomUUID(),
                userId = userId,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = currentTokenHash,
                usedTokenHashes = emptySet(),
                createdAt = now,
                lastUsedAt = now,
                absoluteExpiresAt = absoluteExpiresAt,
                idleExpiresAt = idleExpiresAt,
                revokedAt = null,
            )
    }
}
