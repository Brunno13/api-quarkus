package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionState
import br.com.brunno.features.auth.domain.AuthSessionStatus
import io.quarkus.security.AuthenticationFailedException
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.MultiMap
import io.vertx.core.http.HttpMethod
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.http.HttpServerResponse
import io.vertx.ext.web.RoutingContext
import org.eclipse.microprofile.jwt.JsonWebToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ActiveSessionIdentityAugmentorTest {
    private val now = Instant.parse("2026-12-24T18:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val sessionId = UUID.fromString("22222222-2222-4222-8222-222222222222")

    @Test
    fun `allows active session and aborts revoked session with standardized 401`() {
        val activeState =
            AuthSessionState(
                id = sessionId,
                userId = userId,
                status = AuthSessionStatus.ACTIVE,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        val allowCtx = recordingRoutingContext("PUT", "/profile/me")
        val allowIdentity = jwtIdentity(userId.toString(), sessionId.toString(), allowCtx.context)
        val allowAugmentor = ActiveSessionIdentityAugmentor(stateRepo { activeState }, clock)
        assertSame(allowIdentity, allowAugmentor.validate(allowIdentity))
        assertEquals(0, allowCtx.statusCode)

        val revokedCtx = recordingRoutingContext("PUT", "/profile/me")
        val revokedIdentity = jwtIdentity(userId.toString(), sessionId.toString(), revokedCtx.context)
        val revokedAugmentor =
            ActiveSessionIdentityAugmentor(stateRepo { activeState.copy(status = AuthSessionStatus.REVOKED) }, clock)
        assertThrows(AuthenticationFailedException::class.java) {
            revokedAugmentor.validate(revokedIdentity)
        }
        assertEquals(401, revokedCtx.statusCode)
        assertEquals("Bearer error=\"invalid_token\"", revokedCtx.headers["WWW-Authenticate"])
        assertEquals("no-store", revokedCtx.headers["Cache-Control"])
        assertEquals("no-cache", revokedCtx.headers["Pragma"])
        assertEquals(
            """{"title":"Unauthorized","status":401,"code":"SESSION_REVOKED","detail":"Session is no longer active"}""",
            revokedCtx.body,
        )
    }

    @Test
    fun `localizes SESSION_REVOKED in pt-BR and preserves existing Vary header`() {
        val revokedState =
            AuthSessionState(
                id = sessionId,
                userId = userId,
                status = AuthSessionStatus.REVOKED,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        val ctx = recordingRoutingContext("GET", "/profile/me", acceptLanguage = "pt-BR", initialVary = "Origin")
        val identity = jwtIdentity(userId.toString(), sessionId.toString(), ctx.context)
        val augmentor = ActiveSessionIdentityAugmentor(stateRepo { revokedState }, clock)
        assertThrows(AuthenticationFailedException::class.java) {
            augmentor.validate(identity)
        }
        assertEquals(401, ctx.statusCode)
        assertEquals("pt-BR", ctx.headers["Content-Language"])
        assertEquals("Origin, Accept-Language", ctx.headers["Vary"])
        assertEquals(
            """{"title":"Unauthorized","status":401,"code":"SESSION_REVOKED",""" +
                """"detail":"A sessão não está mais ativa"}""",
            ctx.body,
        )
    }

    @Test
    fun `allows logout and self revocation through while blocking other sessions`() {
        val augmentor = ActiveSessionIdentityAugmentor(stateRepo { null }, clock)

        val logoutCtx = recordingRoutingContext("POST", "/auth/logout")
        val logoutId = jwtIdentity(userId.toString(), sessionId.toString(), logoutCtx.context)
        assertSame(logoutId, augmentor.validate(logoutId))
        assertEquals(0, logoutCtx.statusCode)

        val selfDeleteCtx = recordingRoutingContext("DELETE", "/auth/sessions/$sessionId")
        val selfDeleteId = jwtIdentity(userId.toString(), sessionId.toString(), selfDeleteCtx.context)
        assertSame(selfDeleteId, augmentor.validate(selfDeleteId))
        assertEquals(0, selfDeleteCtx.statusCode)

        val otherId = UUID.randomUUID()
        val otherDeleteCtx = recordingRoutingContext("DELETE", "/auth/sessions/$otherId")
        val otherDeleteId = jwtIdentity(userId.toString(), sessionId.toString(), otherDeleteCtx.context)
        assertThrows(AuthenticationFailedException::class.java) {
            augmentor.validate(otherDeleteId)
        }
        assertEquals(401, otherDeleteCtx.statusCode)
    }

    @Test
    fun `fails closed with 500 without leaking exception details on store failure`() {
        val augmentor =
            ActiveSessionIdentityAugmentor(
                stateRepo { throw IllegalStateException("mongodb-secret-leak") },
                clock,
            )
        val ctx = recordingRoutingContext("GET", "/profile/me")
        val id = jwtIdentity(userId.toString(), sessionId.toString(), ctx.context)
        assertThrows(AuthenticationFailedException::class.java) {
            augmentor.validate(id)
        }
        assertEquals(500, ctx.statusCode)
        assertEquals("no-store", ctx.headers["Cache-Control"])
        assertEquals("no-cache", ctx.headers["Pragma"])
        assertFalse(ctx.body.contains("mongodb-secret-leak"))
    }

    @Test
    fun `bypasses session check on explicit public routes even when a revoked bearer is sent`() {
        val augmentor =
            ActiveSessionIdentityAugmentor(
                stateRepo { error("public route must not query sessions") },
                clock,
            )
        val publicCases =
            listOf(
                "POST" to "/auth/login",
                "POST" to "/auth/refresh",
                "POST" to "/auth/web/login",
                "POST" to "/auth/web/refresh",
                "GET" to "/status",
                "GET" to "/q/health",
                "GET" to "/q/health/ready",
                "GET" to "/q/openapi",
                "OPTIONS" to "/profile/me",
            )
        for ((method, path) in publicCases) {
            val ctx = recordingRoutingContext(method, path)
            val id = jwtIdentity(userId.toString(), sessionId.toString(), ctx.context)
            assertSame(id, augmentor.validate(id))
            assertEquals(0, ctx.statusCode)
        }

        val webLogoutCtx = recordingRoutingContext("POST", "/auth/web/logout")
        val webLogoutId = jwtIdentity(userId.toString(), sessionId.toString(), webLogoutCtx.context)
        assertSame(webLogoutId, augmentor.validate(webLogoutId))
        assertEquals(0, webLogoutCtx.statusCode)

        val getWebLoginCtx = recordingRoutingContext("GET", "/auth/web/login")
        val getWebLoginId = jwtIdentity(userId.toString(), sessionId.toString(), getWebLoginCtx.context)
        assertThrows(AuthenticationFailedException::class.java) {
            ActiveSessionIdentityAugmentor(stateRepo { null }, clock).validate(getWebLoginId)
        }
        assertEquals(401, getWebLoginCtx.statusCode)
    }

    @Test
    fun `rejects missing sid, expired session, foreign session and null routing context`() {
        val expiredIdle =
            AuthSessionState(
                id = sessionId,
                userId = userId,
                status = AuthSessionStatus.ACTIVE,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.minusSeconds(1),
            )
        val foreign = expiredIdle.copy(userId = UUID.randomUUID(), idleExpiresAt = now.plusSeconds(1800))

        for (state in listOf(expiredIdle, foreign)) {
            val ctx = recordingRoutingContext("GET", "/profile/me")
            val id = jwtIdentity(userId.toString(), sessionId.toString(), ctx.context)
            assertThrows(AuthenticationFailedException::class.java) {
                ActiveSessionIdentityAugmentor(stateRepo { state }, clock).validate(id)
            }
            assertEquals(401, ctx.statusCode)
        }

        val noSidCtx = recordingRoutingContext("GET", "/profile/me")
        val noSidId = jwtIdentity(userId.toString(), null, noSidCtx.context)
        assertThrows(AuthenticationFailedException::class.java) {
            ActiveSessionIdentityAugmentor(stateRepo { error("must not query without sid") }, clock).validate(noSidId)
        }
        assertEquals(401, noSidCtx.statusCode)

        val nullCtxIdentity = jwtIdentity(userId.toString(), sessionId.toString(), null)
        assertThrows(AuthenticationFailedException::class.java) {
            ActiveSessionIdentityAugmentor(stateRepo { null }, clock).validate(nullCtxIdentity)
        }
    }

    private fun stateRepo(provider: (UUID) -> AuthSessionState?): AuthSessionRepository =
        object : AuthSessionRepository {
            override fun create(session: AuthSession): AuthSession = error("unused")

            override fun findById(id: UUID): AuthSession? = error("unused")

            override fun findStateById(id: UUID): AuthSessionState? = provider(id)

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

    private fun jwtIdentity(
        sub: String,
        sid: String?,
        routingContext: RoutingContext?,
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
        ) { _, method, args ->
            when (method.name) {
                "isAnonymous" -> false
                "getPrincipal" -> principal
                "getAttribute" -> if (args?.firstOrNull() == "io.vertx.ext.web.RoutingContext") routingContext else null
                else -> null
            }
        } as SecurityIdentity
    }

    private class RecordingRoutingContext(
        var routingContext: RoutingContext? = null,
        var statusCode: Int = 0,
        val headers: MutableMap<String, String> = mutableMapOf(),
        var body: String = "",
    ) {
        val context: RoutingContext
            get() = checkNotNull(routingContext)
    }

    private fun recordingRoutingContext(
        method: String,
        path: String,
        acceptLanguage: String? = null,
        initialVary: String? = null,
    ): RecordingRoutingContext {
        val holder = RecordingRoutingContext()
        val responseHeaders = MultiMap.caseInsensitiveMultiMap()
        if (initialVary != null) {
            responseHeaders.add("Vary", initialVary)
            holder.headers["Vary"] = initialVary
        }
        val response = recordingResponseProxy(holder, responseHeaders)
        val request = recordingRequestProxy(method, acceptLanguage)
        holder.routingContext =
            Proxy.newProxyInstance(
                RoutingContext::class.java.classLoader,
                arrayOf(RoutingContext::class.java),
            ) { _, m, _ ->
                when (m.name) {
                    "request" -> request
                    "response" -> response
                    "normalizedPath" -> path
                    else -> null
                }
            } as RoutingContext
        return holder
    }

    private fun recordingResponseProxy(
        holder: RecordingRoutingContext,
        responseHeaders: MultiMap,
    ): HttpServerResponse {
        var ended = false
        return Proxy.newProxyInstance(
            HttpServerResponse::class.java.classLoader,
            arrayOf(HttpServerResponse::class.java),
        ) { proxy, m, args ->
            when (m.name) {
                "ended" -> {
                    ended
                }

                "headers" -> {
                    responseHeaders
                }

                "setStatusCode" -> {
                    holder.statusCode = args?.firstOrNull() as Int
                    proxy
                }

                "putHeader" -> {
                    val name = args!![0].toString()
                    val value = args[1].toString()
                    responseHeaders.set(name, value)
                    holder.headers[name] = value
                    proxy
                }

                "end" -> {
                    ended = true
                    holder.body = args?.firstOrNull()?.toString().orEmpty()
                    null
                }

                else -> {
                    proxy
                }
            }
        } as HttpServerResponse
    }

    private fun recordingRequestProxy(
        method: String,
        acceptLanguage: String?,
    ): HttpServerRequest =
        Proxy.newProxyInstance(
            HttpServerRequest::class.java.classLoader,
            arrayOf(HttpServerRequest::class.java),
        ) { _, m, args ->
            when (m.name) {
                "method" -> {
                    HttpMethod.valueOf(method)
                }

                "getHeader" -> {
                    val headerName = args?.firstOrNull()?.toString()
                    if (headerName.equals("Accept-Language", ignoreCase = true)) acceptLanguage else null
                }

                else -> {
                    null
                }
            }
        } as HttpServerRequest
}
