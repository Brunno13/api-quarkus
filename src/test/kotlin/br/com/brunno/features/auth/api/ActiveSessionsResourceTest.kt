package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.support.AuthSessionApiTestProfile
import br.com.brunno.support.TestAuthSessionRepository
import br.com.brunno.support.TestTokenIssuer
import br.com.brunno.support.TestUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

@QuarkusTest
@TestProfile(AuthSessionApiTestProfile::class)
class ActiveSessionsResourceTest {
    @Inject
    lateinit var users: TestUserRepository

    @Inject
    lateinit var sessions: TestAuthSessionRepository

    private val now = Instant.now()
    private val user = TestUserRepository.EXISTING_USER
    private val rawToken = "a".repeat(43)

    @BeforeEach
    fun setUp() {
        sessions.clear()
    }

    @Test
    fun `lists active sessions with current marker and private no-store headers`() {
        val current = seedActive(rawToken, userAgent = "Flutter/3.24", ipAddress = "192.0.2.10")
        val other = seedActive("b".repeat(43), userAgent = "curl/8.7", ipAddress = "192.0.2.20")
        val thirdParty =
            AuthSession.open(
                userId = UUID.randomUUID(),
                currentTokenHash = sha256("c".repeat(43)),
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        sessions.seed(thirdParty)
        val token = jwtFor(user.id, current.id)

        val response =
            given()
                .auth()
                .oauth2(token)
                .accept("application/json")
                .`when`()
                .get("/auth/sessions")
                .then()
                .statusCode(200)
                .header("Cache-Control", "private, no-store")
                .header("Pragma", "no-cache")
                .extract()
                .jsonPath()

        val ids = response.getList<String>("sessions.id")
        assertEquals(2, ids.size)
        assertTrue(ids.containsAll(listOf(current.id.toString(), other.id.toString())))
        assertTrue(thirdParty.id.toString() !in ids)
        val currentFlags = response.getList<Boolean>("sessions.current")
        assertEquals(1, currentFlags.count { it })
        assertEquals(listOf("MOBILE", "MOBILE"), response.getList<String>("sessions.channel"))
    }

    @Test
    fun `revokes single session including self and rejects invalid or third party ids`() {
        val current = seedActive(rawToken)
        val other = seedActive("d".repeat(43))
        val thirdParty =
            AuthSession.open(
                userId = UUID.randomUUID(),
                currentTokenHash = sha256("e".repeat(43)),
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        sessions.seed(thirdParty)
        val token = jwtFor(user.id, current.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/not-a-uuid")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/${thirdParty.id}")
            .then()
            .statusCode(404)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/${other.id}")
            .then()
            .statusCode(204)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(other.id)?.status)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/${current.id}")
            .then()
            .statusCode(204)

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(current.id)?.status)
    }

    @Test
    fun `retrying self revocation returns 204 and listing afterwards returns 401 session revoked`() {
        val current = seedActive(rawToken)
        val token = jwtFor(user.id, current.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/${current.id}")
            .then()
            .statusCode(204)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions/${current.id}")
            .then()
            .statusCode(204)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/auth/sessions")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .header("Cache-Control", equalTo("no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body("code", equalTo("SESSION_REVOKED"))
    }

    @Test
    fun `revoked session is blocked with 401 before RBAC and profile resources`() {
        val current = seedActive(rawToken)
        val token = jwtFor(user.id, current.id)
        sessions.revokeIfActive(current.id, now)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/users/${user.id}")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .body("code", equalTo("SESSION_REVOKED"))

        given()
            .auth()
            .oauth2(token)
            .accept("application/json")
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .body("code", equalTo("SESSION_REVOKED"))

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"name":"Should Not Persist"}""")
            .`when`()
            .put("/profile/me")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .body("code", equalTo("SESSION_REVOKED"))

        assertEquals(user.name, users.findById(user.id)?.name)

        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "avatar.png", byteArrayOf(1, 2, 3, 4), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .body("code", equalTo("SESSION_REVOKED"))

        // Public routes must not be locked out if a client still sends a stale Bearer header.
        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/status")
            .then()
            .statusCode(200)
    }

    @Test
    fun `revoked session is blocked with 401 before app modules, admin and RequiresFeature`() {
        val current = seedActive(rawToken)
        val token = jwtFor(user.id, current.id)
        sessions.revokeIfActive(current.id, now)

        for (path in listOf("/app/menu", "/app/home", "/admin/features", "/test-features/reports")) {
            given()
                .auth()
                .oauth2(token)
                .`when`()
                .get(path)
                .then()
                .statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
                .body("code", equalTo("SESSION_REVOKED"))
        }
    }

    @Test
    fun `rejects anonymous calls and invalid includeCurrent with private no-store headers`() {
        val current = seedActive(rawToken)
        val token = jwtFor(user.id, current.id)
        val noSidToken = TestTokenIssuer.sign(user.id.toString(), user.email, setOf("USER"), sid = null)

        given()
            .`when`()
            .get("/auth/sessions")
            .then()
            .statusCode(401)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        given()
            .`when`()
            .delete("/auth/sessions/${current.id}")
            .then()
            .statusCode(401)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        given()
            .`when`()
            .delete("/auth/sessions")
            .then()
            .statusCode(401)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        // Authentication is checked before path UUID validation.
        given()
            .auth()
            .oauth2(noSidToken)
            .`when`()
            .delete("/auth/sessions/not-a-uuid")
            .then()
            .statusCode(401)
            .header("Cache-Control", "no-store")
            .header("Pragma", "no-cache")
            .body("code", equalTo("SESSION_REVOKED"))

        for (badValue in listOf("yes", "1", "TRUE", "invalid")) {
            given()
                .auth()
                .oauth2(token)
                .queryParam("includeCurrent", badValue)
                .`when`()
                .delete("/auth/sessions")
                .then()
                .statusCode(400)
                .header("Cache-Control", "private, no-store")
                .header("Pragma", "no-cache")
        }

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(current.id)?.status)
    }

    @Test
    fun `bulk revoke preserves current by default and revokes all with includeCurrent true`() {
        val current = seedActive(rawToken)
        val other1 = seedActive("f".repeat(43))
        val other2 = seedActive("g".repeat(43))
        val token = jwtFor(user.id, current.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/auth/sessions")
            .then()
            .statusCode(204)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(current.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(other1.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(other2.id)?.status)

        given()
            .auth()
            .oauth2(token)
            .queryParam("includeCurrent", true)
            .`when`()
            .delete("/auth/sessions")
            .then()
            .statusCode(204)

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(current.id)?.status)
    }

    @Test
    fun `admin third-party session endpoints enforce RBAC, headers, ownership and revocation`() {
        val adminId = UUID.randomUUID()
        val adminSession =
            AuthSession.open(
                userId = adminId,
                currentTokenHash = sha256("admin-session-token-seed-1"),
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        sessions.seed(adminSession)
        val userSession = seedActive(rawToken, userAgent = "Mobile/1.0")
        val adminSid = adminSession.id.toString()
        val adminToken =
            TestTokenIssuer.sign(adminId.toString(), "admin@example.com", setOf("ADMIN"), sid = adminSid)
        val userToken = jwtFor(user.id, userSession.id)

        given().get("/admin/users/${user.id}/sessions").then().statusCode(401)
        given()
            .auth()
            .oauth2(userToken)
            .get("/admin/users/${user.id}/sessions")
            .then()
            .statusCode(403)
        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/users/${user.id}/sessions")
            .then()
            .statusCode(200)
            .header("Cache-Control", "private, no-store")
            .header("Pragma", "no-cache")
            .body("sessions.size()", org.hamcrest.Matchers.equalTo(1))
        given()
            .auth()
            .oauth2(adminToken)
            .delete("/admin/users/${user.id}/sessions/${userSession.id}")
            .then()
            .statusCode(204)
            .header("Cache-Control", "private, no-store")
        given()
            .auth()
            .oauth2(adminToken)
            .delete("/admin/users/${user.id}/sessions")
            .then()
            .statusCode(204)
        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/users/${UUID.randomUUID()}/sessions")
            .then()
            .statusCode(404)
    }

    private fun seedActive(
        raw: String,
        userAgent: String? = null,
        ipAddress: String? = null,
    ): AuthSession {
        val session =
            AuthSession.open(
                userId = user.id,
                currentTokenHash = sha256(raw),
                now = now,
                absoluteExpiresAt = now.plusSeconds(2_592_000L),
                idleExpiresAt = now.plusSeconds(604_800L),
                userAgent = userAgent,
                ipAddress = ipAddress,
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
