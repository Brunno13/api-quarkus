package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.support.AuthSessionApiTestProfile
import br.com.brunno.support.TestAuthSessionRepository
import br.com.brunno.support.TestTokenIssuer
import br.com.brunno.support.TestUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.restassured.response.ExtractableResponse
import io.restassured.response.Response
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.notNullValue
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

private const val TEST_WEB_ORIGIN = "https://web.example.com"
private const val TEST_OTHER_CORS_ORIGIN = "https://other.example.com"
private const val TEST_COOKIE_PATH = "/api/auth/web"
private const val TEST_COOKIE_NAME = "__Secure-aqk_refresh"

class WebAuthApiTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        AuthSessionApiTestProfile().getConfigOverrides() +
            mapOf(
                "app.auth.web.enabled" to "true",
                "app.auth.web.allowed-origins" to TEST_WEB_ORIGIN,
                "app.auth.web.cookie-path" to TEST_COOKIE_PATH,
                // Second CORS origin allows exercising WebAuthOriginFilter's own Origin guard via HTTP.
                "quarkus.http.cors.origins" to "$TEST_WEB_ORIGIN,$TEST_OTHER_CORS_ORIGIN",
            )

    override fun getEnabledAlternatives(): Set<Class<*>> = AuthSessionApiTestProfile().getEnabledAlternatives()
}

@QuarkusTest
@TestProfile(AuthSessionApiTestProfile::class)
class WebAuthDisabledTest {
    @Test
    fun `web auth endpoints return 404 before body parsing when channel is disabled by default`() {
        for (path in listOf("/auth/web/login", "/auth/web/refresh", "/auth/web/logout")) {
            val extracted =
                given()
                    .contentType("text/plain")
                    .body("not-json")
                    .`when`()
                    .post(path)
                    .then()
                    .statusCode(404)
                    .extract()
            assertEquals(listOf("no-store"), extracted.headers().getValues("Cache-Control"))
            assertEquals(listOf("no-cache"), extracted.headers().getValues("Pragma"))
        }

        // Path-confusion variants must also never reach the web auth resources when disabled.
        for (variant in listOf("//auth/web/refresh", "/auth//web/refresh", "/auth;a=1/web/refresh")) {
            given()
                .urlEncodingEnabled(false)
                .contentType("text/plain")
                .body("not-json")
                .`when`()
                .post(variant)
                .then()
                .statusCode(404)
        }
    }
}

@QuarkusTest
@TestProfile(WebAuthApiTestProfile::class)
class WebAuthSessionResourceTest {
    @Inject
    lateinit var sessions: TestAuthSessionRepository

    private val user = TestUserRepository.EXISTING_USER
    private val now = Instant.now()
    private val webToken = "test-web-refresh-" + "a".repeat(26)
    private val mobileToken = "test-mob-refresh-" + "b".repeat(26)

    @BeforeEach
    fun clearSessions() {
        sessions.clear()
    }

    @Test
    fun `web refresh rotates cookie with strict attributes and omits refresh token from JSON`() {
        val session = seedSession(webToken, AuthSessionChannel.WEB)

        val response =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header("Sec-Fetch-Site", "same-origin")
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(300))
                .body("channel", equalTo("WEB"))
                .body("idleTimeoutSeconds", equalTo(1800))
                .body("idleExpiresAt", notNullValue())
                .body("sessionExpiresAt", equalTo(session.absoluteExpiresAt.toString()))
                .body("refreshToken", nullValue())
                .body("refreshTokenExpiresAt", nullValue())
                .body("user.id", equalTo(user.id.toString()))
                .extract()

        assertSingleNoStoreHeaders(response)
        val setCookie = response.header("Set-Cookie")
        assertTrue(setCookie.startsWith("$TEST_COOKIE_NAME="))
        assertTrue(setCookie.contains("Path=$TEST_COOKIE_PATH"))
        assertTrue(setCookie.contains("HttpOnly"))
        assertTrue(setCookie.contains("SameSite=Strict"))
        assertTrue(setCookie.contains("Secure"))
        assertFalse(setCookie.contains("Domain=", ignoreCase = true))
        assertFalse(response.header("Access-Control-Allow-Credentials").equals("true", ignoreCase = true))

        val newCookieValue = setCookie.substringAfter("$TEST_COOKIE_NAME=").substringBefore(';')
        assertNotEquals(webToken, newCookieValue)
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(newCookieValue))
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(session.id)?.status)
        assertEquals(setOf(sha256(webToken)), sessions.findById(session.id)?.usedTokenHashes)
    }

    @Test
    fun `web endpoints reject missing or invalid CSRF headers with localized 403 and no Set-Cookie`() {
        seedSession(webToken, AuthSessionChannel.WEB)

        // Missing X-Client-Channel
        val missingChannel =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header("Accept-Language", "pt-BR")
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(403)
                .header("Content-Language", "pt-BR")
                .body("detail", equalTo("Origem da requisição web não permitida"))
                .extract()
        assertSingleNoStoreHeaders(missingChannel)
        assertNull(missingChannel.header("Set-Cookie"))

        // Wrong Sec-Fetch-Site
        val crossSite =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header("Sec-Fetch-Site", "cross-site")
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/logout")
                .then()
                .statusCode(403)
                .extract()
        assertSingleNoStoreHeaders(crossSite)
        assertNull(crossSite.header("Set-Cookie"))

        // Origin allowed by CORS but NOT in app.auth.web.allowed-origins: proves WebAuthOriginFilter rejects it.
        val wrongWebOrigin =
            given()
                .header("Origin", TEST_OTHER_CORS_ORIGIN)
                .header("Accept-Language", "pt-BR")
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(403)
                .header("Content-Language", "pt-BR")
                .body("detail", equalTo("Origem da requisição web não permitida"))
                .extract()
        assertSingleNoStoreHeaders(wrongWebOrigin)
        assertNull(wrongWebOrigin.header("Set-Cookie"))
    }

    @Test
    fun `path-confusion variants never bypass CSRF guard`() {
        seedSession(webToken, AuthSessionChannel.WEB)
        for (variant in listOf("//auth/web/refresh", "/auth//web/refresh", "/auth;a=1/web/refresh")) {
            val status =
                given()
                    .urlEncodingEnabled(false)
                    .header("Origin", TEST_WEB_ORIGIN)
                    .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                    .`when`()
                    .post(variant)
                    .then()
                    .extract()
                    .statusCode()
            assertTrue(status == 403 || status == 404, "Expected 403 or 404 for $variant, got $status")
        }
    }

    @Test
    fun `strict channel isolation rejects mobile token on web and web token on mobile`() {
        val mobile = seedSession(mobileToken, AuthSessionChannel.MOBILE)
        val web = seedSession(webToken, AuthSessionChannel.WEB)

        // MOBILE cookie rejected on WEB refresh with cleared cookie; MOBILE session remains active.
        val mobileOnWeb =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$mobileToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(401)
                .extract()
        assertSingleNoStoreHeaders(mobileOnWeb)
        assertClearedCookie(mobileOnWeb.header("Set-Cookie"))
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(mobile.id)?.status)

        // WEB refresh token rejected on MOBILE refresh; WEB session remains active.
        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$webToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(web.id)?.status)

        // MOBILE bearer rejected on WEB logout; MOBILE session remains active.
        val mobileJwt = jwtFor(user.id, mobile.id)
        val mobileLogout =
            given()
                .auth()
                .oauth2(mobileJwt)
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .`when`()
                .post("/auth/web/logout")
                .then()
                .statusCode(401)
                .extract()
        assertSingleNoStoreHeaders(mobileLogout)
        assertClearedCookie(mobileLogout.header("Set-Cookie"))
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(mobile.id)?.status)
    }

    @Test
    fun `duplicate and missing cookies fail closed with 401 and cleared cookie`() {
        val response1 =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(401)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(response1)

        val dupToken = "test-dup-refresh-" + "c".repeat(26)
        val response2 =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken; $TEST_COOKIE_NAME=$dupToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(401)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(response2)
    }

    @Test
    fun `web logout works with cookie only, with revoked bearer, and rejects cross-session mismatch`() {
        val web1 = seedSession(webToken, AuthSessionChannel.WEB)
        val cookieOnly =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/logout")
                .then()
                .statusCode(204)
                .extract()
        assertSingleNoStoreHeaders(cookieOnly)
        assertClearedCookie(cookieOnly.header("Set-Cookie"))
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(web1.id)?.status)

        // Revoked WEB bearer still succeeds idempotently and clears cookie.
        val revokedJwt = jwtFor(user.id, web1.id)
        val retry =
            given()
                .auth()
                .oauth2(revokedJwt)
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .`when`()
                .post("/auth/web/logout")
                .then()
                .statusCode(204)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(retry)

        // Mismatched Bearer and Cookie belonging to two different WEB sessions must reject 401.
        val tokenA = "test-web-a-" + "a".repeat(32)
        val tokenB = "test-web-b-" + "b".repeat(32)
        val sessionA = seedSession(tokenA, AuthSessionChannel.WEB)
        val sessionB = seedSession(tokenB, AuthSessionChannel.WEB)
        val mismatch =
            given()
                .auth()
                .oauth2(jwtFor(user.id, sessionA.id))
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$tokenB")
                .`when`()
                .post("/auth/web/logout")
                .then()
                .statusCode(401)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(mismatch)
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(sessionA.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(sessionB.id)?.status)
    }

    @Test
    fun `session and sessions endpoints expose channel and idle metadata`() {
        val web = seedSession(webToken, AuthSessionChannel.WEB)
        val mobile = seedSession(mobileToken, AuthSessionChannel.MOBILE)

        given()
            .auth()
            .oauth2(jwtFor(user.id, web.id))
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(200)
            .body("channel", equalTo("WEB"))
            .body("idleTimeoutSeconds", equalTo(1800))
            .body("idleExpiresAt", equalTo(web.refreshExpiresAt.toString()))

        given()
            .auth()
            .oauth2(jwtFor(user.id, mobile.id))
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(200)
            .body("channel", equalTo("MOBILE"))
            .body("idleTimeoutSeconds", equalTo(604800))
            .body("idleExpiresAt", equalTo(mobile.refreshExpiresAt.toString()))

        val channels =
            given()
                .auth()
                .oauth2(jwtFor(user.id, web.id))
                .`when`()
                .get("/auth/sessions")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList<String>("sessions.channel")
                .toSet()
        assertEquals(setOf("WEB", "MOBILE"), channels)
    }

    @Test
    fun `web refresh enforces reuse revocation and rotation limit`() {
        val session = seedSession(webToken, AuthSessionChannel.WEB)
        val rotated = session.rotated(sha256("test-web-next-" + "d".repeat(29)), now, now.plusSeconds(1800))
        sessions.seed(rotated)

        val reuseCookie =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$webToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(401)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(reuseCookie)
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)

        val cappedToken = "test-web-cap-" + "e".repeat(30)
        val used500 = (0 until 500).map { sha256("old-$it") }.toSet()
        val atCap =
            AuthSession(
                id = UUID.randomUUID(),
                userId = user.id,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = sha256(cappedToken),
                usedTokenHashes = used500,
                createdAt = now,
                lastUsedAt = now,
                absoluteExpiresAt = now.plusSeconds(28_800),
                idleExpiresAt = now.plusSeconds(1_800),
                revokedAt = null,
                channel = AuthSessionChannel.WEB,
            )
        sessions.seed(atCap)
        val capCookie =
            given()
                .header("Origin", TEST_WEB_ORIGIN)
                .header(WebAuthOriginFilter.CSRF_HEADER_NAME, WebAuthOriginFilter.CSRF_HEADER_VALUE)
                .header("Cookie", "$TEST_COOKIE_NAME=$cappedToken")
                .`when`()
                .post("/auth/web/refresh")
                .then()
                .statusCode(401)
                .extract()
                .header("Set-Cookie")
        assertClearedCookie(capCookie)
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(atCap.id)?.status)
    }

    private fun assertSingleNoStoreHeaders(response: ExtractableResponse<Response>) {
        assertEquals(listOf("no-store"), response.headers().getValues("Cache-Control"))
        assertEquals(listOf("no-cache"), response.headers().getValues("Pragma"))
    }

    private fun assertClearedCookie(setCookie: String) {
        assertTrue(setCookie.startsWith("$TEST_COOKIE_NAME=;"))
        assertTrue(setCookie.contains("Path=$TEST_COOKIE_PATH"))
        assertTrue(setCookie.contains("Max-Age=0"))
        assertTrue(setCookie.contains("HttpOnly"))
        assertTrue(setCookie.contains("SameSite=Strict"))
        assertTrue(setCookie.contains("Secure"))
        assertFalse(setCookie.contains("Domain=", ignoreCase = true))
    }

    private fun seedSession(
        raw: String,
        channel: AuthSessionChannel,
    ): AuthSession {
        val (abs, idle) = if (channel == AuthSessionChannel.WEB) 28_800L to 1_800L else 2_592_000L to 604_800L
        val session =
            AuthSession.open(
                userId = user.id,
                currentTokenHash = sha256(raw),
                now = now,
                absoluteExpiresAt = now.plusSeconds(abs),
                idleExpiresAt = now.plusSeconds(idle),
                channel = channel,
            )
        sessions.seed(session)
        return session
    }

    private fun jwtFor(
        subject: UUID,
        sid: UUID,
    ): String = TestTokenIssuer.sign(subject.toString(), user.email, setOf("USER"), sid = sid.toString())

    private fun sha256(raw: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
