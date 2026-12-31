package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import org.bson.Document
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Maps refresh session documents. Token material is never rendered in
 * strings; malformed documents fail closed instead of coercing.
 */
object MongoAuthSessionMapper {
    const val ID_FIELD = "_id"
    const val USER_ID_FIELD = "userId"
    const val STATUS_FIELD = "status"
    const val CHANNEL_FIELD = "channel"
    const val CURRENT_TOKEN_HASH_FIELD = "currentTokenHash"
    const val USED_TOKEN_HASHES_FIELD = "usedTokenHashes"
    const val CREATED_AT_FIELD = "createdAt"
    const val LAST_USED_AT_FIELD = "lastUsedAt"
    const val ABSOLUTE_EXPIRES_AT_FIELD = "absoluteExpiresAt"
    const val IDLE_EXPIRES_AT_FIELD = "idleExpiresAt"
    const val REVOKED_AT_FIELD = "revokedAt"
    const val USER_AGENT_FIELD = "userAgent"
    const val IP_ADDRESS_FIELD = "ipAddress"

    fun toDocument(session: AuthSession): Document =
        Document(ID_FIELD, session.id.toString())
            .append(USER_ID_FIELD, session.userId.toString())
            .append(STATUS_FIELD, session.status.name)
            .append(CHANNEL_FIELD, session.channel.name)
            .append(CURRENT_TOKEN_HASH_FIELD, session.currentTokenHash)
            .append(USED_TOKEN_HASHES_FIELD, session.usedTokenHashes.toList())
            .append(CREATED_AT_FIELD, Date.from(session.createdAt))
            .append(LAST_USED_AT_FIELD, Date.from(session.lastUsedAt))
            .append(ABSOLUTE_EXPIRES_AT_FIELD, Date.from(session.absoluteExpiresAt))
            .append(IDLE_EXPIRES_AT_FIELD, Date.from(session.idleExpiresAt))
            .apply {
                session.revokedAt?.let { append(REVOKED_AT_FIELD, Date.from(it)) }
                session.userAgent?.let { append(USER_AGENT_FIELD, it) }
                session.ipAddress?.let { append(IP_ADDRESS_FIELD, it) }
            }

    fun toDomain(document: Document): AuthSession {
        val id = requireUuid(document[ID_FIELD], "session ID")
        val userId = requireUuid(document[USER_ID_FIELD], "user ID")
        val status = requireStatus(document[STATUS_FIELD])
        val channel = requireChannel(document[CHANNEL_FIELD])
        val usedHashes = requireHashList(document[USED_TOKEN_HASHES_FIELD])

        return AuthSession(
            id = id,
            userId = userId,
            status = status,
            currentTokenHash = requireHash(document[CURRENT_TOKEN_HASH_FIELD]),
            usedTokenHashes = usedHashes,
            createdAt = requireInstant(document[CREATED_AT_FIELD], CREATED_AT_FIELD),
            lastUsedAt = requireInstant(document[LAST_USED_AT_FIELD], LAST_USED_AT_FIELD),
            absoluteExpiresAt = requireInstant(document[ABSOLUTE_EXPIRES_AT_FIELD], ABSOLUTE_EXPIRES_AT_FIELD),
            idleExpiresAt = requireInstant(document[IDLE_EXPIRES_AT_FIELD], IDLE_EXPIRES_AT_FIELD),
            revokedAt =
                document[REVOKED_AT_FIELD]?.let {
                    requireInstant(it, REVOKED_AT_FIELD)
                },
            userAgent = requireOptionalString(document[USER_AGENT_FIELD], USER_AGENT_FIELD),
            ipAddress = requireOptionalString(document[IP_ADDRESS_FIELD], IP_ADDRESS_FIELD),
            channel = channel,
        )
    }

    /** Legacy sessions stored before AQK-31 omit `channel` and map to [AuthSessionChannel.MOBILE]. */
    fun requireChannel(value: Any?): AuthSessionChannel {
        if (value == null) return AuthSessionChannel.MOBILE
        require(value is String) { "MongoDB auth session channel must be a string" }
        return try {
            AuthSessionChannel.valueOf(value)
        } catch (error: IllegalArgumentException) {
            throw IllegalStateException("MongoDB auth session channel is unknown", error)
        }
    }

    private fun requireOptionalString(
        value: Any?,
        field: String,
    ): String? {
        if (value == null) return null
        require(value is String) { "MongoDB auth session $field must be a string" }
        return value
    }

    private fun requireUuid(
        value: Any?,
        label: String,
    ): UUID {
        require(value is String) { "MongoDB auth session $label must be a string" }
        return canonicalSessionUuid(value)
            ?: error("MongoDB auth session $label is not a canonical UUID")
    }

    private fun requireStatus(value: Any?): AuthSessionStatus {
        require(value is String) { "MongoDB auth session status must be a string" }
        return try {
            AuthSessionStatus.valueOf(value)
        } catch (error: IllegalArgumentException) {
            throw IllegalStateException("MongoDB auth session status is unknown", error)
        }
    }

    private fun requireHash(value: Any?): String {
        require(value is String && HASH_PATTERN.matches(value)) {
            "MongoDB auth session token hash must be lowercase SHA-256 hex"
        }
        return value
    }

    private fun requireHashList(value: Any?): Set<String> {
        require(value is List<*> && value.all { it is String }) {
            "MongoDB auth session used token hashes must be a string list"
        }
        return value.map(::requireHash).toSet()
    }

    private fun requireInstant(
        value: Any?,
        field: String,
    ): Instant {
        require(value is Date) { "MongoDB auth session $field must be a date" }
        return value.toInstant()
    }

    private val HASH_PATTERN = Regex("[0-9a-f]{64}")
}
