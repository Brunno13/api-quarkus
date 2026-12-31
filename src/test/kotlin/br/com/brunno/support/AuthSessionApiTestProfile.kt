package br.com.brunno.support

import br.com.brunno.features.auth.application.IssuedAccessToken
import br.com.brunno.features.auth.application.TokenIssuer
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.users.domain.User
import io.quarkus.test.junit.QuarkusTestProfile
import io.smallrye.jwt.build.Jwt
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Enables the refresh session HTTP contract without MongoDB. Session state
 * lives in [TestAuthSessionRepository]; access tokens are signed with the
 * test RSA key so protected endpoints verify them for real.
 */
class AuthSessionApiTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.auth.sessions.enabled" to "true",
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestUserRepository::class.java,
            TestAuthSessionRepository::class.java,
            TestTokenIssuer::class.java,
        )
}

@Alternative
@ApplicationScoped
class TestAuthSessionRepository : AuthSessionRepository {
    private val sessions = ConcurrentHashMap<UUID, AuthSession>()
    val revokedIds = mutableListOf<UUID>()

    fun clear() {
        sessions.clear()
        revokedIds.clear()
    }

    fun seed(session: AuthSession) {
        sessions[session.id] = session
    }

    fun all(): Collection<AuthSession> = sessions.values

    override fun create(session: AuthSession): AuthSession = seed(session).let { session }

    override fun findById(id: UUID): AuthSession? = sessions[id]

    override fun findActiveByUserId(
        userId: UUID,
        now: Instant,
    ): List<AuthSession> =
        sessions.values
            .filter { it.userId == userId && it.isActiveAt(now) }
            .sortedByDescending { it.lastUsedAt }

    override fun findByTokenHash(tokenHash: String): AuthSession? =
        sessions.values.firstOrNull {
            it.currentTokenHash == tokenHash || tokenHash in it.usedTokenHashes
        }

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
        var result: AuthSession? = null
        sessions.computeIfPresent(sessionId) { _, current ->
            val eligible =
                current.status == AuthSessionStatus.ACTIVE &&
                    current.currentTokenHash == expectedCurrentHash &&
                    (expectedChannel == null || current.channel == expectedChannel) &&
                    current.usedTokenHashes.size < maxRotations &&
                    now.isBefore(current.absoluteExpiresAt) &&
                    now.isBefore(current.idleExpiresAt)
            if (!eligible) {
                return@computeIfPresent current
            }
            val rotated =
                current.rotated(
                    newTokenHash = newTokenHash,
                    now = now,
                    idleExpiresAt = idleExpiresAt,
                    userAgent = AuthSession.sanitizeUserAgent(userAgent) ?: current.userAgent,
                    ipAddress = AuthSession.sanitizeIpAddress(ipAddress) ?: current.ipAddress,
                    maxRotations = maxRotations,
                )
            result = rotated
            rotated
        }
        return result
    }

    override fun revokeIfActive(
        sessionId: UUID,
        now: Instant,
    ): Boolean {
        var revokedNow = false
        sessions.computeIfPresent(sessionId) { _, current ->
            if (current.status != AuthSessionStatus.ACTIVE) {
                return@computeIfPresent current
            }
            revokedNow = true
            current.revoked(now)
        }
        if (revokedNow) revokedIds += sessionId
        return revokedNow
    }

    override fun revokeActiveByUserId(
        userId: UUID,
        excludeSessionId: UUID?,
        now: Instant,
    ): Long {
        var count = 0L
        sessions.keys.toList().forEach { id ->
            if (excludeSessionId != null && id == excludeSessionId) return@forEach
            val existing = sessions[id] ?: return@forEach
            if (existing.userId == userId && revokeIfActive(id, now)) {
                count++
            }
        }
        return count
    }

    override fun countActiveByChannel(now: Instant): Map<AuthSessionChannel, Long> {
        val active = sessions.values.filter { it.isActiveAt(now) }
        return mapOf(
            AuthSessionChannel.MOBILE to active.count { it.channel == AuthSessionChannel.MOBILE }.toLong(),
            AuthSessionChannel.WEB to active.count { it.channel == AuthSessionChannel.WEB }.toLong(),
        )
    }
}

@Alternative
@ApplicationScoped
class TestTokenIssuer : TokenIssuer {
    var failure: RuntimeException? = null

    override fun issue(
        user: User,
        sessionId: UUID,
    ): IssuedAccessToken = issue(user, sessionId, 900L)

    override fun issue(
        user: User,
        sessionId: UUID,
        ttlSeconds: Long,
    ): IssuedAccessToken {
        failure?.let { throw it }
        val now = Instant.now()
        val token =
            Jwt
                .issuer("api-quarkus")
                .subject(user.id.toString())
                .upn(user.email)
                .groups(user.roles.map { it.name }.toSet())
                .claim("sid", sessionId.toString())
                .claim("iat", now.epochSecond)
                .claim("exp", now.plusSeconds(ttlSeconds).epochSecond)
                .sign()
        return IssuedAccessToken(token, ttlSeconds)
    }

    companion object {
        /** Signs a token for tests that need custom claims or omissions. */
        fun sign(
            subject: String,
            email: String,
            roles: Set<String>,
            sid: String?,
            expired: Boolean = false,
        ): String {
            val now = ZonedDateTime.now(ZoneOffset.UTC)
            val builder =
                Jwt
                    .issuer("api-quarkus")
                    .subject(subject)
                    .upn(email)
                    .groups(roles)
            sid?.let { builder.claim("sid", it) }
            return if (expired) {
                builder
                    .claim("iat", now.minusSeconds(3600).toInstant().epochSecond)
                    .claim("exp", now.minusSeconds(300).toInstant().epochSecond)
                    .sign()
            } else {
                builder
                    .claim("iat", now.toInstant().epochSecond)
                    .claim("exp", now.plusSeconds(900).toInstant().epochSecond)
                    .sign()
            }
        }
    }
}
