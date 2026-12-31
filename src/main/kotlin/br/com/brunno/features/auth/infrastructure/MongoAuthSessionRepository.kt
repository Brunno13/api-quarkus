package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionState
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import br.com.brunno.features.auth.domain.sessionTime
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.ABSOLUTE_EXPIRES_AT_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.CHANNEL_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.CURRENT_TOKEN_HASH_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.IDLE_EXPIRES_AT_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.ID_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.IP_ADDRESS_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.LAST_USED_AT_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.REVOKED_AT_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.STATUS_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.USED_TOKEN_HASHES_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.USER_AGENT_FIELD
import br.com.brunno.features.auth.infrastructure.MongoAuthSessionMapper.USER_ID_FIELD
import com.mongodb.MongoException
import com.mongodb.WriteConcern
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.Projections
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates
import org.bson.Document
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * MongoDB persistence for refresh sessions (infrastructure only).
 * Created by the session CDI producer; not itself a CDI bean.
 *
 * Rotation and revocation are single-document atomic operations, so concurrent
 * requests against one session cannot issue two tokens from the same state.
 * Any MongoDB error propagates and fails the request closed.
 */
class MongoAuthSessionRepository internal constructor(
    mongoClient: MongoClient,
    databaseName: String,
) : AuthSessionRepository {
    companion object {
        const val COLLECTION_NAME: String = "auth_sessions"

        /** MongoDB duplicate-key error code (E11000). */
        private const val DUPLICATE_KEY_ERROR_CODE: Int = 11000

        private val HASH_PATTERN: Regex = Regex("[0-9a-f]{64}")
    }

    private val collection: MongoCollection<Document>

    init {
        require(databaseName.isNotBlank()) { "MongoDB database name is required" }
        collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection(COLLECTION_NAME)
                .withWriteConcern(WriteConcern.JOURNALED)
    }

    override fun create(session: AuthSession): AuthSession {
        try {
            collection.insertOne(MongoAuthSessionMapper.toDocument(session))
        } catch (error: MongoException) {
            // A fresh UUID and a fresh 256-bit hash cannot legitimately
            // collide; treat any unique-key violation as an unexpected state
            // instead of retrying.
            if (error.code == DUPLICATE_KEY_ERROR_CODE) {
                throw IllegalStateException("MongoDB auth session unique constraint violation", error)
            }
            throw error
        }
        return session
    }

    override fun findById(id: UUID): AuthSession? =
        collection
            .find(Filters.eq(ID_FIELD, id.toString()))
            .first()
            ?.let(MongoAuthSessionMapper::toDomain)

    override fun findStateById(id: UUID): AuthSessionState? {
        val document =
            collection
                .find(Filters.eq(ID_FIELD, id.toString()))
                .projection(
                    Projections.include(
                        ID_FIELD,
                        USER_ID_FIELD,
                        STATUS_FIELD,
                        CHANNEL_FIELD,
                        ABSOLUTE_EXPIRES_AT_FIELD,
                        IDLE_EXPIRES_AT_FIELD,
                    ),
                ).first()
                ?: return null
        val storedId =
            (document[ID_FIELD] as? String)?.let(::canonicalSessionUuid)
                ?: error("MongoDB auth session ID is invalid")
        val userId =
            (document[USER_ID_FIELD] as? String)?.let(::canonicalSessionUuid)
                ?: error("MongoDB auth session user ID is invalid")
        val statusName = document[STATUS_FIELD] as? String ?: error("MongoDB auth session status must be a string")
        val status = AuthSessionStatus.valueOf(statusName)
        val channel = MongoAuthSessionMapper.requireChannel(document[CHANNEL_FIELD])
        val absoluteExpiresAt =
            (document[ABSOLUTE_EXPIRES_AT_FIELD] as? Date)?.toInstant()
                ?: error("MongoDB auth session absoluteExpiresAt must be a date")
        val idleExpiresAt =
            (document[IDLE_EXPIRES_AT_FIELD] as? Date)?.toInstant()
                ?: error("MongoDB auth session idleExpiresAt must be a date")
        return AuthSessionState(
            id = storedId,
            userId = userId,
            status = status,
            absoluteExpiresAt = absoluteExpiresAt,
            idleExpiresAt = idleExpiresAt,
            channel = channel,
        )
    }

    override fun findActiveByUserId(
        userId: UUID,
        now: Instant,
    ): List<AuthSession> = findActiveSessions(userId, now, channel = null)

    override fun findActiveByUserIdAndChannel(
        userId: UUID,
        channel: AuthSessionChannel,
        now: Instant,
    ): List<AuthSession> = findActiveSessions(userId, now, channel = channel)

    private fun findActiveSessions(
        userId: UUID,
        now: Instant,
        channel: AuthSessionChannel?,
    ): List<AuthSession> {
        val current = Date.from(now.sessionTime())
        val filters =
            mutableListOf(
                Filters.eq(USER_ID_FIELD, userId.toString()),
                Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                Filters.gt(ABSOLUTE_EXPIRES_AT_FIELD, current),
                Filters.gt(IDLE_EXPIRES_AT_FIELD, current),
            )
        channel?.let { filters += sessionChannelFilter(it) }
        return collection
            .find(Filters.and(filters))
            .sort(Sorts.descending(LAST_USED_AT_FIELD))
            .map(MongoAuthSessionMapper::toDomain)
            .toList()
    }

    override fun findByTokenHash(tokenHash: String): AuthSession? =
        collection
            .find(
                Filters.or(
                    Filters.eq(CURRENT_TOKEN_HASH_FIELD, tokenHash),
                    Filters.eq(USED_TOKEN_HASHES_FIELD, tokenHash),
                ),
            ).first()
            ?.let(MongoAuthSessionMapper::toDomain)

    @Suppress("LongParameterList")
    override fun rotateCurrentTokenHash(
        sessionId: UUID,
        expectedCurrentHash: String,
        newTokenHash: String,
        now: Instant,
        idleExpiresAt: Instant,
        userAgent: String?,
        ipAddress: String?,
        expectedChannel: AuthSessionChannel?,
        maxRotations: Int,
    ): AuthSession? {
        // Validate before mutating: a malformed or repeated hash must fail
        // closed without corrupting the stored session state.
        require(HASH_PATTERN.matches(newTokenHash)) {
            "New token hash must be lowercase SHA-256 hex"
        }
        require(newTokenHash != expectedCurrentHash) {
            "Rotation requires a fresh token hash"
        }
        require(maxRotations in 1..AuthSession.MAX_ROTATIONS) {
            "Rotation capacity must be between 1 and ${AuthSession.MAX_ROTATIONS}"
        }
        if (!idleExpiresAt.sessionTime().isAfter(now.sessionTime())) return null
        val conditions =
            mutableListOf(
                Filters.eq(ID_FIELD, sessionId.toString()),
                Filters.eq(CURRENT_TOKEN_HASH_FIELD, expectedCurrentHash),
                Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                Filters.lte(LAST_USED_AT_FIELD, Date.from(now)),
                Filters.nin(USED_TOKEN_HASHES_FIELD, expectedCurrentHash, newTokenHash),
                Filters.exists("$USED_TOKEN_HASHES_FIELD.${maxRotations - 1}", false),
                Filters.gt(ABSOLUTE_EXPIRES_AT_FIELD, Date.from(now)),
                Filters.gt(IDLE_EXPIRES_AT_FIELD, Date.from(now)),
            )
        expectedChannel?.let { conditions += sessionChannelFilter(it) }
        val updates =
            mutableListOf(
                Updates.set(CURRENT_TOKEN_HASH_FIELD, newTokenHash),
                Updates.set(LAST_USED_AT_FIELD, Date.from(now)),
                Updates.set(IDLE_EXPIRES_AT_FIELD, Date.from(idleExpiresAt)),
                Updates.push(USED_TOKEN_HASHES_FIELD, expectedCurrentHash),
            )
        AuthSession.sanitizeUserAgent(userAgent)?.let { updates += Updates.set(USER_AGENT_FIELD, it) }
        AuthSession.sanitizeIpAddress(ipAddress)?.let { updates += Updates.set(IP_ADDRESS_FIELD, it) }
        val document =
            collection.findOneAndUpdate(
                Filters.and(conditions),
                Updates.combine(updates),
                FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
            )
        return document?.let(MongoAuthSessionMapper::toDomain)
    }

    override fun revokeIfActive(
        sessionId: UUID,
        now: Instant,
    ): Boolean {
        val revokedAt = Document("\$max", listOf("\$$LAST_USED_AT_FIELD", Date.from(now)))
        val result =
            collection.updateOne(
                Filters.and(
                    Filters.eq(ID_FIELD, sessionId.toString()),
                    Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                ),
                // A lagging replica clock must not prevent logout or backdate revocation.
                listOf(
                    Document(
                        "\$set",
                        Document(STATUS_FIELD, AuthSessionStatus.REVOKED.name)
                            .append(REVOKED_AT_FIELD, revokedAt),
                    ),
                ),
            )
        return result.modifiedCount == 1L
    }

    override fun revokeActiveByUserId(
        userId: UUID,
        excludeSessionId: UUID?,
        now: Instant,
    ): Long {
        val filter =
            if (excludeSessionId != null) {
                Filters.and(
                    Filters.eq(USER_ID_FIELD, userId.toString()),
                    Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                    Filters.ne(ID_FIELD, excludeSessionId.toString()),
                )
            } else {
                Filters.and(
                    Filters.eq(USER_ID_FIELD, userId.toString()),
                    Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                )
            }
        val revokedAt = Document("\$max", listOf("\$$LAST_USED_AT_FIELD", Date.from(now)))
        val result =
            collection.updateMany(
                filter,
                listOf(
                    Document(
                        "\$set",
                        Document(STATUS_FIELD, AuthSessionStatus.REVOKED.name)
                            .append(REVOKED_AT_FIELD, revokedAt),
                    ),
                ),
            )
        return result.modifiedCount
    }

    override fun countActiveByChannel(now: Instant): Map<AuthSessionChannel, Long> {
        val current = Date.from(now.sessionTime())
        val activeBase =
            listOf(
                Filters.eq(STATUS_FIELD, AuthSessionStatus.ACTIVE.name),
                Filters.gt(ABSOLUTE_EXPIRES_AT_FIELD, current),
                Filters.gt(IDLE_EXPIRES_AT_FIELD, current),
            )
        val mobile =
            collection.countDocuments(Filters.and(activeBase + sessionChannelFilter(AuthSessionChannel.MOBILE)))
        val web =
            collection.countDocuments(Filters.and(activeBase + sessionChannelFilter(AuthSessionChannel.WEB)))
        return mapOf(
            AuthSessionChannel.MOBILE to mobile,
            AuthSessionChannel.WEB to web,
        )
    }
}

private fun sessionChannelFilter(channel: AuthSessionChannel) =
    when (channel) {
        AuthSessionChannel.MOBILE -> {
            Filters.or(
                Filters.eq(CHANNEL_FIELD, AuthSessionChannel.MOBILE.name),
                Filters.exists(CHANNEL_FIELD, false),
                Filters.eq(CHANNEL_FIELD, null),
            )
        }

        AuthSessionChannel.WEB -> {
            Filters.eq(CHANNEL_FIELD, AuthSessionChannel.WEB.name)
        }
    }
