package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.ChangePasswordRequest
import br.com.brunno.features.auth.application.ChangePasswordUseCase
import br.com.brunno.features.auth.application.InvalidCredentialsException
import br.com.brunno.features.auth.application.InvalidInitialPasswordException
import br.com.brunno.features.auth.application.InvalidSessionException
import br.com.brunno.features.auth.application.LoginAttemptDecision
import br.com.brunno.features.auth.application.LoginAttemptRateLimiter
import br.com.brunno.features.auth.application.LoginRateLimitAdmissionService
import br.com.brunno.features.auth.application.LoginRateLimitExceededException
import br.com.brunno.features.auth.application.PasswordHasher
import br.com.brunno.features.auth.application.SessionNotFoundException
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.net.SocketAddress
import jakarta.ws.rs.BadRequestException
import org.eclipse.microprofile.jwt.JsonWebToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ChangePasswordResourceUnitTest {
    private val resource =
        ChangePasswordResource(
            changePasswordUseCase =
                ChangePasswordUseCase(
                    sessions = unusedSessions(),
                    users = unusedUsers(),
                    credentials = unusedCredentials(),
                    passwordHasher = unusedHasher(),
                    admissionService =
                        LoginRateLimitAdmissionService(
                            object : LoginAttemptRateLimiter {
                                override fun reserveAttempt(
                                    normalizedEmail: String,
                                    clientIp: String,
                                ): LoginAttemptDecision = LoginAttemptDecision.Allowed
                            },
                        ),
                    clock = Clock.fixed(Instant.parse("2026-12-23T18:00:00Z"), ZoneOffset.UTC),
                ),
            identity = unusedIdentity(),
        )

    @Test
    fun `maps domain and security exceptions safely`() {
        assertEquals(401, resource.passwordError(InvalidCredentialsException()).status)
        assertEquals(400, resource.passwordError(InvalidInitialPasswordException()).status)

        val limited = resource.passwordError(LoginRateLimitExceededException(55))
        assertEquals(429, limited.status)
        assertEquals("55", limited.getHeaderString("Retry-After"))

        assertEquals(401, resource.passwordError(InvalidSessionException()).status)
        assertEquals(404, resource.passwordError(SessionNotFoundException()).status)
        assertEquals(401, resource.passwordError(UnauthorizedException()).status)
        assertEquals(403, resource.passwordError(ForbiddenException()).status)
        assertEquals(400, resource.passwordError(BadRequestException()).status)

        val internal = resource.passwordError(IllegalStateException("secret-leak-marker"))
        assertEquals(500, internal.status)
        assertFalse(internal.entity.toString().contains("secret-leak-marker"))
    }

    @Test
    fun `dto redacts passwords in toString`() {
        val req = ChangePasswordRequest("old-secret-pw", "new-secret-pw-1234567890")
        assertEquals("old-secret-pw", req.currentPassword)
        assertEquals("new-secret-pw-1234567890", req.newPassword)
        assertFalse(req.toString().contains("old-secret-pw"))
        assertFalse(req.toString().contains("new-secret-pw-1234567890"))
        assertEquals(
            "ChangePasswordRequest(currentPassword=[REDACTED], newPassword=[REDACTED])",
            req.toString(),
        )
    }

    @Test
    fun `changePassword validates body, identity, peer address and updates credential`() {
        val now = Instant.parse("2026-12-23T18:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val user = User(UUID.randomUUID(), "Alice", "alice@example.org", setOf(UserRole.USER))
        val session = AuthSession.open(user.id, "a".repeat(64), now, now.plusSeconds(3600), now.plusSeconds(1800))
        val other = AuthSession.open(user.id, "b".repeat(64), now, now.plusSeconds(3600), now.plusSeconds(1800))
        val sessionMap = mutableMapOf(session.id to session, other.id to other)
        var currentHash = "hash:old-strong-password-123"
        val useCase =
            ChangePasswordUseCase(
                sessions =
                    object : AuthSessionRepository {
                        override fun create(session: AuthSession): AuthSession = session

                        override fun findById(id: UUID): AuthSession? = sessionMap[id]

                        override fun findActiveByUserId(
                            userId: UUID,
                            now: Instant,
                        ): List<AuthSession> = sessionMap.values.filter { it.userId == userId && it.isActiveAt(now) }

                        override fun findByTokenHash(tokenHash: String): AuthSession? = null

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
                        ): AuthSession? = null

                        override fun revokeIfActive(
                            sessionId: UUID,
                            now: Instant,
                        ): Boolean = false

                        override fun revokeActiveByUserId(
                            userId: UUID,
                            excludeSessionId: UUID?,
                            now: Instant,
                        ): Long {
                            sessionMap.keys.toList().forEach { id ->
                                if (id != excludeSessionId) sessionMap[id] = sessionMap.getValue(id).revoked(now)
                            }
                            return 1L
                        }
                    },
                users =
                    object : UserRepository {
                        override fun findById(id: UUID): User? = user.takeIf { it.id == id }

                        override fun findByEmail(email: String): User? = user.takeIf { it.email == email }

                        override fun create(user: User): User = user
                    },
                credentials =
                    object : UserCredentialRepository {
                        override fun findByUserId(userId: UUID): UserCredential? =
                            UserCredential(userId, currentHash).takeIf { it.userId == user.id }

                        override fun create(credential: UserCredential): UserCredential = credential

                        override fun updatePasswordHash(
                            userId: UUID,
                            newPasswordHash: String,
                        ): Boolean {
                            currentHash = newPasswordHash
                            return true
                        }
                    },
                passwordHasher =
                    object : PasswordHasher {
                        override fun hash(rawPassword: String): String = "hash:$rawPassword"

                        override fun verify(
                            rawPassword: String,
                            encodedHash: String,
                        ): Boolean = encodedHash == "hash:$rawPassword"
                    },
                admissionService =
                    LoginRateLimitAdmissionService(
                        object : LoginAttemptRateLimiter {
                            override fun reserveAttempt(
                                normalizedEmail: String,
                                clientIp: String,
                            ): LoginAttemptDecision = LoginAttemptDecision.Allowed
                        },
                    ),
                clock = clock,
            )

        val validResource = ChangePasswordResource(useCase, jwtIdentity(user.id.toString(), session.id.toString()))
        assertThrows(BadRequestException::class.java) {
            validResource.changePassword(null, requestWithIp("192.0.2.10"))
        }
        assertThrows(IllegalStateException::class.java) {
            validResource.changePassword(
                ChangePasswordRequest("old-strong-password-123", "new-strong-password-456"),
                requestWithIp(null),
            )
        }
        val missingSidResource = ChangePasswordResource(useCase, jwtIdentity(user.id.toString(), null))
        assertThrows(InvalidSessionException::class.java) {
            missingSidResource.changePassword(
                ChangePasswordRequest("old-strong-password-123", "new-strong-password-456"),
                requestWithIp("192.0.2.10"),
            )
        }

        val response =
            validResource.changePassword(
                ChangePasswordRequest("old-strong-password-123", "new-strong-password-456"),
                requestWithIp("192.0.2.10"),
            )
        assertEquals(204, response.status)
        assertEquals("hash:new-strong-password-456", currentHash)
        assertEquals(AuthSessionStatus.ACTIVE, sessionMap[session.id]?.status)
        assertEquals(AuthSessionStatus.REVOKED, sessionMap[other.id]?.status)
    }

    private fun jwtIdentity(
        sub: String,
        sid: String?,
    ): SecurityIdentity {
        val principal =
            Proxy.newProxyInstance(
                JsonWebToken::class.java.classLoader,
                arrayOf(JsonWebToken::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getSubject" -> sub
                    "getClaim" -> if (args?.firstOrNull() == "sid") sid else null
                    else -> null
                }
            } as JsonWebToken
        return Proxy.newProxyInstance(
            SecurityIdentity::class.java.classLoader,
            arrayOf(SecurityIdentity::class.java),
        ) { _, method, _ ->
            if (method.name == "getPrincipal") principal else error("Unexpected identity call")
        } as SecurityIdentity
    }

    private fun requestWithIp(ip: String?): HttpServerRequest {
        val address =
            ip?.let {
                Proxy.newProxyInstance(
                    SocketAddress::class.java.classLoader,
                    arrayOf(SocketAddress::class.java),
                ) { _, method, _ -> if (method.name == "hostAddress") it else null } as SocketAddress
            }
        return Proxy.newProxyInstance(
            HttpServerRequest::class.java.classLoader,
            arrayOf(HttpServerRequest::class.java),
        ) { _, method, _ ->
            if (method.name == "remoteAddress") address else null
        } as HttpServerRequest
    }

    private fun unusedIdentity(): SecurityIdentity =
        Proxy.newProxyInstance(
            SecurityIdentity::class.java.classLoader,
            arrayOf(SecurityIdentity::class.java),
        ) { _, _, _ -> error("Unexpected identity call") } as SecurityIdentity

    private fun unusedSessions(): AuthSessionRepository =
        object : AuthSessionRepository {
            override fun create(session: AuthSession): AuthSession = error("unused")

            override fun findById(id: UUID): AuthSession? = error("unused")

            override fun findActiveByUserId(
                userId: UUID,
                now: Instant,
            ): List<AuthSession> = error("unused")

            override fun findByTokenHash(tokenHash: String): AuthSession? = error("unused")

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
            ): AuthSession? = error("unused")

            override fun revokeIfActive(
                sessionId: UUID,
                now: Instant,
            ): Boolean = error("unused")

            override fun revokeActiveByUserId(
                userId: UUID,
                excludeSessionId: UUID?,
                now: Instant,
            ): Long = error("unused")
        }

    private fun unusedUsers(): UserRepository =
        object : UserRepository {
            override fun findById(id: UUID): User? = error("unused")

            override fun findByEmail(email: String): User? = error("unused")

            override fun create(user: User): User = error("unused")
        }

    private fun unusedCredentials(): UserCredentialRepository =
        object : UserCredentialRepository {
            override fun findByUserId(userId: UUID): UserCredential? = error("unused")

            override fun create(credential: UserCredential): UserCredential = error("unused")

            override fun updatePasswordHash(
                userId: UUID,
                newPasswordHash: String,
            ): Boolean = error("unused")
        }

    private fun unusedHasher(): PasswordHasher =
        object : PasswordHasher {
            override fun hash(rawPassword: String): String = error("unused")

            override fun verify(
                rawPassword: String,
                encodedHash: String,
            ): Boolean = error("unused")
        }
}
