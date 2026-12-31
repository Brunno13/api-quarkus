package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.application.AuthenticatePersistedUserUseCase
import br.com.brunno.features.auth.application.InvalidCredentialsException
import br.com.brunno.features.auth.application.IssuedAccessToken
import br.com.brunno.features.auth.application.IssuedRefreshToken
import br.com.brunno.features.auth.application.LoginAttemptDecision
import br.com.brunno.features.auth.application.LoginAttemptRateLimiter
import br.com.brunno.features.auth.application.LoginPersistedUserUseCase
import br.com.brunno.features.auth.application.LoginRateLimitAdmissionService
import br.com.brunno.features.auth.application.LoginRateLimitExceededException
import br.com.brunno.features.auth.application.PasswordHasher
import br.com.brunno.features.auth.application.RefreshTokenGenerator
import br.com.brunno.features.auth.application.SessionPolicy
import br.com.brunno.features.auth.application.TokenIssuer
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import br.com.brunno.shared.error.ApiErrorResponse
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.net.SocketAddress
import jakarta.validation.ConstraintViolationException
import jakarta.ws.rs.BadRequestException
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.Response
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/** Transport mapping tests; CDI and HTTP are validated in a separate prod-profile checkpoint. */
class ProductionAuthResourceUnitTest {
    private val user =
        User(
            UUID.fromString("00000000-0000-0000-0000-000000000321"),
            "Example Admin",
            "admin@example.com",
            setOf(UserRole.ADMIN, UserRole.USER),
        )

    @Test
    fun `successful login maps UUID roles and signed bearer token without hashes`() {
        val issuer = RecordingIssuer()
        val response = resource(issuer).login(LoginRequest(" ADMIN@EXAMPLE.COM ", "valid-password"), httpRequest())

        assertEquals("signed-jwt-for-test", response.accessToken)
        assertEquals("Bearer", response.tokenType)
        assertEquals(900L, response.expiresIn)
        assertEquals(user.id.toString(), response.user.id)
        assertEquals("admin@example.com", response.user.email)
        assertEquals("Example Admin", response.user.name)
        assertEquals(setOf("USER", "ADMIN"), response.user.roles)
        assertEquals(1, issuer.calls)
    }

    @Test
    fun `invalid password does not issue token`() {
        val issuer = RecordingIssuer()
        assertThrows(InvalidCredentialsException::class.java) {
            resource(issuer).login(LoginRequest("admin@example.com", "invalid-password"), httpRequest())
        }
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `unknown user does not issue token`() {
        val issuer = RecordingIssuer()
        assertThrows(InvalidCredentialsException::class.java) {
            resource(issuer).login(LoginRequest("missing@example.com", "valid-password"), httpRequest())
        }
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `token issuer failure is not converted to invalid credentials`() {
        val issuer = RecordingIssuer().apply { fail = true }
        val error =
            assertThrows(IllegalStateException::class.java) {
                resource(issuer).login(LoginRequest("admin@example.com", "valid-password"), httpRequest())
            }
        assertEquals("Signing unavailable", error.message)
        assertEquals(1, issuer.calls)
    }

    @Test
    fun `login response string does not leak token or user email`() {
        val response =
            resource(RecordingIssuer())
                .login(LoginRequest("admin@example.com", "valid-password"), httpRequest())
        assertFalse(response.toString().contains(response.accessToken))
        assertFalse(response.toString().contains(response.refreshToken))
        assertFalse(response.toString().contains(response.user.email))
        assertFalse(response.user.toString().contains(response.user.email))
        assertTrue(response.toString().contains("[REDACTED]"))
    }

    @Test
    fun `admission receives normalized identity and peer IP before successful login`() {
        val limiter = RecordingLimiter()
        val issuer = RecordingIssuer()
        val response =
            resource(issuer, limiter).login(
                LoginRequest(" ADMIN@EXAMPLE.COM ", "valid-password"),
                httpRequest("192.0.2.17"),
            )
        assertEquals("signed-jwt-for-test", response.accessToken)
        assertEquals(listOf("admin@example.com" to "192.0.2.17"), limiter.calls)
        assertEquals(1, issuer.calls)
    }

    @Test
    fun `rejected admission prevents authentication and token issuance`() {
        val limiter = RecordingLimiter(LoginAttemptDecision.Rejected(43L))
        val issuer = RecordingIssuer()
        val error =
            assertThrows(LoginRateLimitExceededException::class.java) {
                resource(issuer, limiter).login(
                    LoginRequest("admin@example.com", "valid-password"),
                    httpRequest(),
                )
            }
        assertEquals(43L, error.retryAfterSeconds)
        assertEquals(1, limiter.calls.size)
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `counter store failure never falls back to unthrottled authentication`() {
        val limiter =
            RecordingLimiter().apply {
                failure = IllegalStateException("counter unavailable")
            }
        val issuer = RecordingIssuer()
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                resource(issuer, limiter).login(
                    LoginRequest("admin@example.com", "valid-password"),
                    httpRequest(),
                )
            }
        assertEquals("counter unavailable", thrown.message)
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `missing peer address fails closed before touching the counter`() {
        val limiter = RecordingLimiter()
        val issuer = RecordingIssuer()
        assertThrows(IllegalStateException::class.java) {
            resource(issuer, limiter).login(
                LoginRequest("admin@example.com", "valid-password"),
                httpRequest(null),
            )
        }
        assertTrue(limiter.calls.isEmpty())
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `missing body and parser or validation errors use the same safe 400 without admission`() {
        val limiter = RecordingLimiter()
        val issuer = RecordingIssuer()
        val endpoint = resource(issuer, limiter)
        val missing = assertThrows(BadRequestException::class.java) { endpoint.login(null, httpRequest()) }
        val malformed = WebApplicationException(user.email, Response.Status.BAD_REQUEST)
        val mismatch = MismatchedInputException.from(null, LoginRequest::class.java, user.email)
        val invalid = ConstraintViolationException(user.email, emptySet())
        for (failure in listOf(missing, malformed, invalid, mismatch)) {
            assertError(endpoint.loginError(failure), ApiErrorResponse("Bad Request", 400, "Invalid login request"))
        }
        assertTrue(limiter.calls.isEmpty())
        assertEquals(0, issuer.calls)
    }

    @Test
    fun `login errors preserve generic credential and rate limit contracts`() {
        val endpoint = resource(RecordingIssuer())
        val credentials = endpoint.loginError(InvalidCredentialsException())
        assertError(credentials, ApiErrorResponse("Unauthorized", 401, "Invalid credentials"))
        val blocked = endpoint.loginError(LoginRateLimitExceededException(37))
        assertError(blocked, ApiErrorResponse("Too Many Requests", 429, "Too many login attempts"), "37")
    }

    @Test
    fun `operational failures produce one fixed event without parameters or exception details`() {
        val endpoint = resource(RecordingIssuer())
        val logger = Logger.getLogger(ProductionAuthResource::class.java.name)
        val events = mutableListOf<LogRecord>()
        val handler =
            object : Handler() {
                override fun publish(record: LogRecord) {
                    events.add(record)
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        logger.addHandler(handler)
        try {
            val cause = IllegalArgumentException("v1:identity:1:${UUID.randomUUID()}")
            val failure = IllegalStateException("${user.email} ${UUID.randomUUID()}", cause)
            val response = endpoint.loginError(failure)
            assertError(response, ApiErrorResponse("Internal Server Error", 500, "Login processing failed"))
        } finally {
            logger.removeHandler(handler)
        }
        val event = events.single()
        assertEquals("Login processing failed", event.message)
        assertTrue(event.parameters.isNullOrEmpty())
        assertNull(event.thrown)
    }

    @Test
    fun `underlying HTTP errors cannot forward a private body or internal headers`() {
        val internal =
            Response
                .serverError()
                .entity(user.email)
                .header("X-Internal", UUID.randomUUID().toString())
                .build()
        val response = resource(RecordingIssuer()).loginError(WebApplicationException(internal))
        assertError(response, ApiErrorResponse("Internal Server Error", 500, "Login processing failed"))
        assertNull(response.getHeaderString("X-Internal"))
    }

    @Test
    fun `media negotiation errors preserve status without leaking the original response`() {
        val endpoint = resource(RecordingIssuer())
        val cases =
            mapOf(
                Response.Status.NOT_ACCEPTABLE to "Requested response media type is not supported",
                Response.Status.UNSUPPORTED_MEDIA_TYPE to "Request media type is not supported",
            )
        for ((status, detail) in cases) {
            val original =
                Response
                    .status(status)
                    .entity(user.email)
                    .header("X-Internal", user.email)
                    .build()
            val response = endpoint.loginError(WebApplicationException(original))
            assertError(response, ApiErrorResponse(status.reasonPhrase, status.statusCode, detail))
            assertNull(response.getHeaderString("X-Internal"))
        }
    }

    private fun assertError(
        response: Response,
        expected: ApiErrorResponse,
        retryAfter: String? = null,
    ) {
        assertEquals(expected.status, response.status)
        assertEquals("application/json", response.mediaType.toString())
        val actual = response.entity as ApiErrorResponse
        assertEquals(expected.title, actual.title)
        assertEquals(expected.status, actual.status)
        assertEquals(expected.detail, actual.detail)
        assertEquals(expected.code, actual.code)
        assertTrue(!actual.detailKey.isNullOrBlank())
        assertEquals(retryAfter, response.getHeaderString("Retry-After"))
    }

    private fun httpRequest(peerIp: String? = "192.0.2.17"): HttpServerRequest {
        val address = peerIp?.let { SocketAddress.inetSocketAddress(53321, it) }
        return Proxy.newProxyInstance(
            HttpServerRequest::class.java.classLoader,
            arrayOf(HttpServerRequest::class.java),
        ) { _, method, args ->
            when (method.name) {
                "remoteAddress" -> address
                "getHeader" -> if (args?.firstOrNull() == "User-Agent") "UnitTest/1.0" else null
                "toString" -> "test-http-request"
                else -> error("Unexpected HTTP method: ${method.name}")
            }
        } as HttpServerRequest
    }

    private class RecordingLimiter(
        private val decision: LoginAttemptDecision = LoginAttemptDecision.Allowed,
    ) : LoginAttemptRateLimiter {
        val calls = mutableListOf<Pair<String, String>>()
        var failure: RuntimeException? = null

        override fun reserveAttempt(
            normalizedEmail: String,
            clientIp: String,
        ): LoginAttemptDecision {
            calls += normalizedEmail to clientIp
            failure?.let { throw it }
            return decision
        }
    }

    private fun resource(issuer: RecordingIssuer): ProductionAuthResource = resource(issuer, RecordingLimiter())

    private fun resource(
        issuer: RecordingIssuer,
        limiter: LoginAttemptRateLimiter,
    ): ProductionAuthResource {
        val users =
            object : UserRepository {
                override fun findByEmail(email: String): User? = user.takeIf { it.email == email }

                override fun findById(id: UUID): User? = error("Unexpected findById")

                override fun create(user: User): User = error("Unexpected create")
            }
        val credentials =
            object : UserCredentialRepository {
                override fun findByUserId(userId: UUID): UserCredential? {
                    val credential = UserCredential(user.id, "stored-hash")
                    return credential.takeIf { userId == user.id }
                }

                override fun create(credential: UserCredential): UserCredential = error("Unexpected create")

                override fun updatePasswordHash(
                    userId: UUID,
                    newPasswordHash: String,
                ): Boolean = error("Unexpected updatePasswordHash")
            }
        val hasher =
            object : PasswordHasher {
                override fun hash(rawPassword: String): String = "dummy-hash"

                override fun verify(
                    rawPassword: String,
                    encodedHash: String,
                ): Boolean {
                    val passwordMatches = rawPassword == "valid-password"
                    val hashMatches = encodedHash == "stored-hash"
                    return passwordMatches && hashMatches
                }
            }
        return ProductionAuthResource(
            LoginPersistedUserUseCase(
                AuthenticatePersistedUserUseCase(users, credentials, hasher),
                issuer,
                RecordingSessions(),
                FixedRefreshGenerator(),
                SessionPolicy(2_592_000L, 604_800L),
                Clock.fixed(Instant.parse("2026-12-19T21:00:00Z"), ZoneOffset.UTC),
            ),
            LoginRateLimitAdmissionService(limiter),
        )
    }

    private class RecordingSessions : AuthSessionRepository {
        override fun create(session: AuthSession): AuthSession = session

        override fun findById(id: UUID): AuthSession? = null

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> = emptyList()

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
        ): Long = 0L
    }

    private class FixedRefreshGenerator : RefreshTokenGenerator {
        private val issued = IssuedRefreshToken("fixed-refresh-token", "b".repeat(64))

        override fun generate(): IssuedRefreshToken = issued

        override fun hash(rawToken: String): String = issued.tokenHash
    }

    private class RecordingIssuer : TokenIssuer {
        var calls = 0
        var fail = false

        override fun issue(
            user: User,
            sessionId: UUID,
        ): IssuedAccessToken {
            calls++
            if (fail) throw IllegalStateException("Signing unavailable")
            return IssuedAccessToken("signed-jwt-for-test", 900L)
        }
    }
}
