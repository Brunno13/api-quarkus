package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.api.dto.LoginRequest
import br.com.brunno.features.auth.api.dto.WebSessionResponse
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
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.auth.infrastructure.RawWebAuthSettings
import br.com.brunno.features.auth.infrastructure.WebAuthSettingsProducer
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import io.vertx.core.MultiMap
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.net.SocketAddress
import jakarta.ws.rs.BadRequestException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class WebAuthLoginResourceUnitTest {
    private val now = Instant.parse("2026-12-31T05:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val webOrigin = "https://web.example.com"
    private val rawRefresh = "test-web-issued-" + "a".repeat(27)
    private val policy =
        WebAuthPolicy(
            enabled = true,
            allowedOrigins = setOf(webOrigin),
            cookieSecure = true,
            cookiePath = "/api/auth/web",
            accessTokenTtlSeconds = 300L,
            sessionPolicy = SessionPolicy(28_800L, 1_800L),
            maxRotations = 500,
            maxActiveSessions = 3,
        )

    @Test
    fun `web login issues HttpOnly cookie and short-lived access token without refresh token in body`() {
        var limiterCalls = 0
        val resource = createResource(policy, onReserve = { limiterCalls++ })
        val req = requestProxy(origin = webOrigin, channel = "web")

        val response = resource.login(LoginRequest("user@example.com", "correct-password"), req)
        assertEquals(200, response.status)
        val cookie = response.getHeaderString("Set-Cookie")
        assertTrue(cookie.startsWith("__Secure-aqk_refresh=$rawRefresh;"))
        assertTrue(cookie.contains("Path=/api/auth/web"))
        assertTrue(cookie.contains("Max-Age=1800"))
        assertTrue(cookie.contains("HttpOnly; SameSite=Strict; Secure"))
        assertFalse(cookie.contains("Domain="))
        val body = response.entity as WebSessionResponse
        assertEquals(300L, body.expiresIn)
        assertEquals("WEB", body.channel)
        assertEquals(1800L, body.idleTimeoutSeconds)
        assertEquals(1, limiterCalls)
    }

    @Test
    fun `web origin filter validates path normalization, Origin, Sec-Fetch-Site and X-Client-Channel`() {
        assertTrue(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth/web/login")))
        assertTrue(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("//auth/web/login")))
        assertTrue(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth//web/refresh/")))
        assertTrue(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth;a=1/web;b=2/refresh")))
        assertTrue(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth/web")))
        assertFalse(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth/login")))
        assertFalse(WebAuthOriginFilter.isWebAuthPath(WebAuthOriginFilter.normalizedPath("/auth/web2")))

        assertEquals(
            404,
            WebAuthOriginFilter.evaluateGuard("POST", requestProxy(webOrigin, "web"), WebAuthPolicy.DEFAULT)?.status,
        )
        assertEquals(403, WebAuthOriginFilter.evaluateGuard("POST", requestProxy(webOrigin, null), policy)?.status)
        assertEquals(null, WebAuthOriginFilter.evaluateGuard("POST", requestProxy(webOrigin, "web"), policy))

        assertTrue(WebAuthOriginFilter.isSameOriginCsrfValid(requestProxy(webOrigin, "web"), policy))
        assertTrue(
            WebAuthOriginFilter.isSameOriginCsrfValid(
                requestProxy(webOrigin, "web", secFetchSite = null),
                policy,
            ),
        )
        assertFalse(WebAuthOriginFilter.isSameOriginCsrfValid(requestProxy(webOrigin, null), policy))
        assertFalse(WebAuthOriginFilter.isSameOriginCsrfValid(requestProxy("https://evil.example", "web"), policy))
        assertFalse(
            WebAuthOriginFilter.isSameOriginCsrfValid(
                requestProxy(webOrigin, "web", secFetchSite = "cross-site"),
                policy,
            ),
        )
    }

    @Test
    fun `WebRefreshCookieCodec extracts, formats and clears cookies safely`() {
        assertEquals(RefreshCookieLookup.Missing, WebRefreshCookieCodec.extract(emptyList(), policy))
        assertEquals(
            RefreshCookieLookup.Valid(rawRefresh),
            WebRefreshCookieCodec.extract(listOf("other=1; __Secure-aqk_refresh=$rawRefresh"), policy),
        )
        assertEquals(
            RefreshCookieLookup.InvalidOrDuplicate,
            WebRefreshCookieCodec.extract(
                listOf("__Secure-aqk_refresh=$rawRefresh; __Secure-aqk_refresh=$rawRefresh"),
                policy,
            ),
        )
        assertEquals(
            RefreshCookieLookup.InvalidOrDuplicate,
            WebRefreshCookieCodec.extract(listOf("__Secure-aqk_refresh=short"), policy),
        )
        assertThrows(IllegalArgumentException::class.java) {
            WebRefreshCookieCodec.formatSetCookie("bad;value", 60L, policy)
        }
        val devPolicy =
            WebAuthSettingsProducer.validate(
                RawWebAuthSettings(enabled = true, rawOrigins = "http://localhost:5173", cookieSecure = false),
                production = false,
            )
        val devCookie = WebRefreshCookieCodec.formatSetCookie(rawRefresh, 120L, devPolicy)
        assertTrue(devCookie.startsWith("aqk_refresh=$rawRefresh;"))
        assertFalse(devCookie.contains("; Secure"))
        val clearedDev = WebRefreshCookieCodec.formatClearCookie(devPolicy)
        assertTrue(clearedDev.startsWith("aqk_refresh=;"))
        assertTrue(clearedDev.contains("Max-Age=0"))
    }

    @Test
    fun `web login rejects null body and maps domain and unexpected errors safely`() {
        val resource = createResource(policy, onReserve = {})
        assertThrows(BadRequestException::class.java) {
            resource.login(null, requestProxy(webOrigin, "web"))
        }
        assertEquals(401, resource.webLoginError(InvalidCredentialsException()).status)
        assertEquals(429, resource.webLoginError(LoginRateLimitExceededException(30L)).status)
        assertEquals(500, resource.webLoginError(IllegalStateException("secret-leak")).status)
    }

    @Test
    fun `WebAuthSettingsProducer accepts valid prod and non-prod cookie settings`() {
        val valid =
            WebAuthSettingsProducer.validate(
                RawWebAuthSettings(
                    enabled = true,
                    rawOrigins = "https://web.example.com",
                    cookiePath = "/api/auth/web",
                ),
                production = true,
            )
        assertEquals("__Secure-aqk_refresh", valid.cookieName)
        assertEquals("/api/auth/web", valid.cookiePath)

        val dev =
            WebAuthSettingsProducer.validate(
                RawWebAuthSettings(enabled = true, rawOrigins = "http://localhost:5173", cookieSecure = false),
                production = false,
            )
        assertEquals("aqk_refresh", dev.cookieName)
    }

    @Test
    fun `WebAuthSettingsProducer rejects invalid cookie, origin and TTL settings`() {
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(
                RawWebAuthSettings(enabled = true, rawOrigins = "https://web.example.com", cookieSecure = false),
                production = true,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(RawWebAuthSettings(enabled = true), production = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(
                RawWebAuthSettings(enabled = true, rawOrigins = "http://web.example.com"),
                production = true,
            )
        }
        for (badPath in listOf("/", "/auth/web/", "/api/../auth/web", "/profile/me", "/api/auth/web;SameSite=None")) {
            assertThrows(IllegalArgumentException::class.java) {
                WebAuthSettingsProducer.validate(
                    RawWebAuthSettings(enabled = true, rawOrigins = "https://web.example.com", cookiePath = badPath),
                    production = true,
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(RawWebAuthSettings(accessTokenTtlSeconds = 901L), production = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(RawWebAuthSettings(idleTtlSeconds = 28_801L), production = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAuthSettingsProducer.validate(RawWebAuthSettings(maxActiveSessions = 21), production = true)
        }
    }

    private fun createResource(
        webPolicy: WebAuthPolicy,
        onReserve: () -> Unit,
    ): WebAuthLoginResource {
        val user = User(UUID.randomUUID(), "Web User", "user@example.com", setOf(UserRole.USER))
        val users =
            object : UserRepository {
                override fun create(user: User): User = user

                override fun findById(id: UUID): User? = user.takeIf { it.id == id }

                override fun findByEmail(email: String): User? = user.takeIf { it.email == email }
            }
        val creds =
            object : UserCredentialRepository {
                override fun findByUserId(userId: UUID): UserCredential? = UserCredential(user.id, "hash")

                override fun create(credential: UserCredential): UserCredential = credential

                override fun updatePasswordHash(
                    userId: UUID,
                    newPasswordHash: String,
                ): Boolean = true
            }
        val hasher =
            object : PasswordHasher {
                override fun hash(rawPassword: String): String = "hash"

                override fun verify(
                    rawPassword: String,
                    encodedHash: String,
                ): Boolean = rawPassword == "correct-password"
            }
        val stored = mutableListOf<AuthSession>()
        val sessions =
            object : AuthSessionRepository {
                override fun create(session: AuthSession): AuthSession = session.also { stored += it }

                override fun findById(id: UUID): AuthSession? = stored.firstOrNull { it.id == id }

                override fun findActiveByUserId(
                    userId: UUID,
                    now: Instant,
                ): List<AuthSession> = stored.filter { it.userId == userId && it.isActiveAt(now) }

                override fun findByTokenHash(tokenHash: String): AuthSession? =
                    stored.firstOrNull {
                        it.currentTokenHash == tokenHash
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
        val generator =
            object : RefreshTokenGenerator {
                override fun generate(): IssuedRefreshToken = IssuedRefreshToken(rawRefresh, "a".repeat(64))

                override fun hash(rawToken: String): String = "a".repeat(64)
            }
        val issuer =
            object : TokenIssuer {
                override fun issue(
                    user: User,
                    sessionId: UUID,
                ): IssuedAccessToken = IssuedAccessToken("jwt-900", 900L)

                override fun issue(
                    user: User,
                    sessionId: UUID,
                    ttlSeconds: Long,
                ): IssuedAccessToken = IssuedAccessToken("jwt-$ttlSeconds", ttlSeconds)
            }
        val loginUseCase =
            LoginPersistedUserUseCase(
                authenticate = AuthenticatePersistedUserUseCase(users, creds, hasher),
                tokenIssuer = issuer,
                sessions = sessions,
                refreshTokenGenerator = generator,
                sessionPolicy = SessionPolicy(2_592_000L, 604_800L),
                clock = clock,
            )
        val admission =
            LoginRateLimitAdmissionService(
                limiter =
                    object : LoginAttemptRateLimiter {
                        override fun reserveAttempt(
                            normalizedEmail: String,
                            clientIp: String,
                        ): LoginAttemptDecision {
                            onReserve()
                            return LoginAttemptDecision.Allowed
                        }
                    },
            )
        return WebAuthLoginResource(loginUseCase, admission, webPolicy, clock)
    }

    private fun requestProxy(
        origin: String?,
        channel: String?,
        secFetchSite: String? = "same-origin",
    ): HttpServerRequest {
        val headers = MultiMap.caseInsensitiveMultiMap()
        if (origin != null) headers.add("Origin", origin)
        if (channel != null) headers.add("X-Client-Channel", channel)
        if (secFetchSite != null) headers.add("Sec-Fetch-Site", secFetchSite)
        val addr =
            Proxy.newProxyInstance(
                SocketAddress::class.java.classLoader,
                arrayOf(SocketAddress::class.java),
            ) { _, method, _ -> if (method.name == "hostAddress") "192.0.2.10" else null } as SocketAddress
        return Proxy.newProxyInstance(
            HttpServerRequest::class.java.classLoader,
            arrayOf(HttpServerRequest::class.java),
        ) { _, method, args ->
            when (method.name) {
                "headers" -> headers
                "getHeader" -> headers.get(args?.firstOrNull()?.toString())
                "remoteAddress" -> addr
                else -> null
            }
        } as HttpServerRequest
    }
}
