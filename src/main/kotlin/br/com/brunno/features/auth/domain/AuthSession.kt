package br.com.brunno.features.auth.domain

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Sessions have one wire and storage precision, independent of JWT NumericDate. */
internal fun Instant.sessionTime(): Instant = truncatedTo(ChronoUnit.MILLIS)

internal fun canonicalSessionUuid(value: String): UUID? =
    runCatching { UUID.fromString(value) }.getOrNull()?.takeIf { it.toString() == value }

/** Lifecycle of a persisted refresh session. */
enum class AuthSessionStatus {
    ACTIVE,
    REVOKED,
}

/** Client channel bound to a persisted refresh session (AQK-31). */
enum class AuthSessionChannel {
    MOBILE,
    WEB,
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
    createdAt: Instant,
    lastUsedAt: Instant,
    absoluteExpiresAt: Instant,
    idleExpiresAt: Instant,
    revokedAt: Instant?,
    userAgent: String? = null,
    ipAddress: String? = null,
    val channel: AuthSessionChannel = AuthSessionChannel.MOBILE,
) {
    val createdAt = createdAt.sessionTime()
    val lastUsedAt = lastUsedAt.sessionTime()
    val absoluteExpiresAt = absoluteExpiresAt.sessionTime()
    val idleExpiresAt = idleExpiresAt.sessionTime()
    val revokedAt = revokedAt?.sessionTime()
    val userAgent: String? = sanitizeUserAgent(userAgent)
    val ipAddress: String? = sanitizeIpAddress(ipAddress)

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
        require(!this.createdAt.isAfter(this.lastUsedAt)) {
            "A session cannot be used before creation"
        }
        require(this.lastUsedAt.isBefore(this.absoluteExpiresAt)) {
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
        userAgent: String? = this.userAgent,
        ipAddress: String? = this.ipAddress,
        maxRotations: Int = MAX_ROTATIONS,
    ): AuthSession {
        require(maxRotations in 1..MAX_ROTATIONS) {
            "Rotation capacity must be between 1 and $MAX_ROTATIONS"
        }
        require(HASH_PATTERN.matches(newTokenHash)) {
            "Current token hash must be lowercase SHA-256 hex"
        }
        require(newTokenHash != currentTokenHash) {
            "Rotation requires a fresh token hash"
        }
        require(usedTokenHashes.size < maxRotations && newTokenHash !in usedTokenHashes) {
            "Rotation requires capacity and an unused successor"
        }
        require(isActiveAt(now)) { "Only active sessions may rotate" }
        require(!now.sessionTime().isBefore(lastUsedAt)) {
            "Rotation cannot move the last use instant backwards"
        }
        require(idleExpiresAt.sessionTime().isAfter(now.sessionTime())) {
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
            userAgent = sanitizeUserAgent(userAgent) ?: this.userAgent,
            ipAddress = sanitizeIpAddress(ipAddress) ?: this.ipAddress,
            channel = channel,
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
            userAgent = userAgent,
            ipAddress = ipAddress,
            channel = channel,
        )
    }

    override fun toString(): String =
        "AuthSession(id=$id, userId=$userId, status=$status, channel=$channel, " +
            "createdAt=$createdAt, lastUsedAt=$lastUsedAt, " +
            "absoluteExpiresAt=$absoluteExpiresAt, idleExpiresAt=$idleExpiresAt)"

    companion object {
        const val MAX_ROTATIONS = 10_000
        const val MAX_USER_AGENT_LENGTH = 256
        const val MAX_IP_ADDRESS_LENGTH = 64
        private val HASH_PATTERN = Regex("[0-9a-f]{64}")

        /** Removes control characters, trims whitespace and caps length for safe storage and display. */
        fun sanitizeUserAgent(raw: String?): String? {
            if (raw == null) return null
            val cleaned = raw.filterNot(Char::isISOControl).trim()
            return cleaned.takeIf { it.isNotEmpty() }?.take(MAX_USER_AGENT_LENGTH)
        }

        /** Keeps only bounded printable origin addresses without control characters. */
        fun sanitizeIpAddress(raw: String?): String? {
            if (raw == null) return null
            val trimmed = raw.trim()
            return trimmed.takeIf {
                it.isNotEmpty() && it.length <= MAX_IP_ADDRESS_LENGTH && it.none(Char::isISOControl)
            }
        }

        /** Opens a new session with explicit absolute and idle deadlines. */
        fun open(
            userId: UUID,
            currentTokenHash: String,
            now: Instant,
            absoluteExpiresAt: Instant,
            idleExpiresAt: Instant,
            userAgent: String? = null,
            ipAddress: String? = null,
            channel: AuthSessionChannel = AuthSessionChannel.MOBILE,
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
                userAgent = userAgent,
                ipAddress = ipAddress,
                channel = channel,
            )
    }
}
