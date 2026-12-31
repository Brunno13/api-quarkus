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
import org.hamcrest.Matchers.hasItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.logging.Logger
import java.util.logging.StreamHandler

@QuarkusTest
@TestProfile(AuthSessionApiTestProfile::class)
class AuthSessionResourceTest {
    @Inject
    lateinit var sessions: TestAuthSessionRepository

    @Inject
    lateinit var issuer: TestTokenIssuer

    private val user = TestUserRepository.EXISTING_USER
    private val now = Instant.now()
    private val rawToken = "test-refresh-token-0123456789abcdef0123456789abcdef"

    @BeforeEach
    fun clearSessions() {
        sessions.clear()
    }

    @Test
    fun `refresh rotates the session and returns the full token pair`() {
        val session = seedActive(rawToken)

        val response =
            given()
                .contentType("application/json")
                .body("""{"refreshToken":"$rawToken"}""")
                .`when`()
                .post("/auth/refresh")
                .then()
                .statusCode(200)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(900))
                .body("sessionExpiresAt", equalTo(session.absoluteExpiresAt.toString()))
                .body("user.id", equalTo(user.id.toString()))
                .body("user.email", equalTo(user.email))
                .body("user.name", equalTo(user.name))
                .body("user.roles", hasItem("USER"))
                .extract()
                .`as`(Map::class.java)

        val newAccessToken = response["accessToken"] as String
        val newRefreshToken = response["refreshToken"] as String
        assertTrue(newAccessToken.isNotBlank())
        assertNotEquals(rawToken, newRefreshToken)

        val stored = sessions.findById(session.id)
        assertEquals(AuthSessionStatus.ACTIVE, stored?.status)
        assertNotEquals(sha256(rawToken), stored?.currentTokenHash)
        assertEquals(setOf(sha256(rawToken)), stored?.usedTokenHashes)
        assertEquals(session.absoluteExpiresAt, stored?.absoluteExpiresAt)
        assertEquals(stored?.idleExpiresAt.toString(), response["refreshTokenExpiresAt"])
    }

    @Test
    fun `refresh expiry never exceeds the absolute deadline`() {
        val now = Instant.now()
        val deadline = Instant.ofEpochMilli(now.plusSeconds(3600).toEpochMilli())
        sessions.seed(
            AuthSession.open(user.id, sha256(rawToken), now, deadline, deadline),
        )
        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(200)
            .body("refreshTokenExpiresAt", equalTo(deadline.toString()))
            .body("sessionExpiresAt", equalTo(deadline.toString()))
    }

    @Test
    fun `refreshed session rotates again with the new token`() {
        seedActive(rawToken)
        val first =
            given()
                .contentType("application/json")
                .body("""{"refreshToken":"$rawToken"}""")
                .`when`()
                .post("/auth/refresh")
                .then()
                .statusCode(200)
                .extract()
                .path<String>("refreshToken")

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$first"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(200)
            .body("tokenType", equalTo("Bearer"))
    }

    @Test
    fun `unknown refresh token is rejected with the generic 401`() {
        seedActive(rawToken)

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"unknown-token-0123456789abcdef0123456789abcdef"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
            .body(
                "title",
                equalTo("Unauthorized"),
                "status",
                equalTo(401),
                "detail",
                equalTo("Invalid refresh token"),
            )
    }

    @Test
    fun `reused refresh token is rejected and revokes the session`() {
        val session = seedActive(rawToken)
        // Simulate a previous rotation: the presented hash is already used.
        val rotated = session.rotated(sha256("rotated-token"), now, now.plusSeconds(604_800L))
        sessions.seed(rotated)

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
            .body("detail", equalTo("Invalid refresh token"))

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
    }

    @Test
    fun `refresh of a revoked session is rejected`() {
        val session = seedActive(rawToken)
        sessions.seed(session.revoked(now))

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
    }

    @Test
    fun `refresh of an absolutely expired session is rejected`() {
        val session = seedActive(rawToken)
        sessions.seed(
            AuthSession(
                id = session.id,
                userId = session.userId,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = session.currentTokenHash,
                usedTokenHashes = emptySet(),
                createdAt = now.minusSeconds(100),
                lastUsedAt = now.minusSeconds(100),
                absoluteExpiresAt = now.minusSeconds(1),
                idleExpiresAt = now.minusSeconds(1),
                revokedAt = null,
            ),
        )

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
    }

    @Test
    fun `malformed refresh requests use the safe 400 contract`() {
        seedActive(rawToken)

        for (
        body in
        listOf(
            "{}",
            """{"refreshToken":""}""",
            """{"refreshToken":"short"}""",
            """{"refreshToken":123}""",
            "not-json",
        )
        ) {
            given()
                .contentType("application/json")
                .body(body)
                .`when`()
                .post("/auth/refresh")
                .then()
                .statusCode(400)
                .body(
                    "title",
                    equalTo("Bad Request"),
                    "status",
                    equalTo(400),
                    "detail",
                    equalTo("Invalid refresh request"),
                )
        }
    }

    @Test
    fun `missing refresh body is rejected`() {
        given()
            .contentType("application/json")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(400)
    }

    @Test
    fun `logout revokes the current session and is idempotent`() {
        val session = seedActive(rawToken)
        val token = jwtFor(user.id, session.id)

        repeat(2) {
            given()
                .auth()
                .oauth2(token)
                .contentType("application/json")
                .`when`()
                .post("/auth/logout")
                .then()
                .statusCode(204)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
        }

        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
    }

    @Test
    fun `logout prevents further refresh of the session`() {
        val session = seedActive(rawToken)
        val token = jwtFor(user.id, session.id)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(204)

        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(401)
    }

    @Test
    fun `logout without an access token is rejected`() {
        given()
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(401)
    }

    @Test
    fun `logout with an unknown session does not reveal its existence`() {
        val token = jwtFor(user.id, UUID.randomUUID())

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(404)
            .body(
                "title",
                equalTo("Not Found"),
                "status",
                equalTo(404),
                "detail",
                equalTo("Session not found"),
            )
    }

    @Test
    fun `logout cannot revoke a session owned by another user`() {
        val session = seedActive(rawToken)
        val otherUser = user.copy(id = UUID.fromString("00000000-0000-0000-0000-000000000999"))
        val token = jwtFor(otherUser.id, session.id)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(404)

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(session.id)?.status)
    }

    @Test
    fun `logout with a token without sid is rejected`() {
        val session = seedActive(rawToken)
        val token = TestTokenIssuer.sign(user.id.toString(), user.email, setOf("USER"), sid = null)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(401)

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(session.id)?.status)
    }

    @Test
    fun `session restores the identity of an active session`() {
        val session = seedActive(rawToken)
        val token = jwtFor(user.id, session.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(200)
            .header("Cache-Control", "no-store")
            .header("Pragma", "no-cache")
            .body(
                "sessionId",
                equalTo(session.id.toString()),
                "expiresAt",
                equalTo(session.absoluteExpiresAt.toString()),
                "channel",
                equalTo("MOBILE"),
                "idleTimeoutSeconds",
                equalTo(604800),
                "idleExpiresAt",
                equalTo(session.refreshExpiresAt.toString()),
                "user.id",
                equalTo(user.id.toString()),
                "user.email",
                equalTo(user.email),
                "user.name",
                equalTo(user.name),
            )
    }

    @Test
    fun `session of a revoked session is rejected`() {
        val session = seedActive(rawToken)
        sessions.seed(session.revoked(now))
        val token = jwtFor(user.id, session.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .header("Cache-Control", equalTo("no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body(
                "title",
                equalTo("Unauthorized"),
                "status",
                equalTo(401),
                "code",
                equalTo("SESSION_REVOKED"),
                "detail",
                equalTo("Session is no longer active"),
            )
    }

    @Test
    fun `session of an expired session is rejected`() {
        val session = seedActive(rawToken)
        sessions.seed(
            AuthSession(
                id = session.id,
                userId = session.userId,
                status = AuthSessionStatus.ACTIVE,
                currentTokenHash = session.currentTokenHash,
                usedTokenHashes = emptySet(),
                createdAt = session.createdAt,
                lastUsedAt = session.lastUsedAt,
                absoluteExpiresAt = now.plusSeconds(2_592_000L),
                idleExpiresAt = now.minusSeconds(1),
                revokedAt = null,
            ),
        )
        val token = jwtFor(user.id, session.id)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(401)
            .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
            .body("code", equalTo("SESSION_REVOKED"))
    }

    @Test
    fun `session without an access token is rejected`() {
        given()
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(401)
    }

    @Test
    fun `expired access token cannot use session endpoints`() {
        val session = seedActive(rawToken)
        val token =
            TestTokenIssuer.sign(
                user.id.toString(),
                user.email,
                setOf("USER"),
                sid = session.id.toString(),
                expired = true,
            )

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/auth/session")
            .then()
            .statusCode(401)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .`when`()
            .post("/auth/logout")
            .then()
            .statusCode(401)

        assertEquals(AuthSessionStatus.ACTIVE, sessions.findById(session.id)?.status)
    }

    @Test
    fun `refresh error responses never echo request token material`() {
        val session = seedActive(rawToken)

        // The first rotation succeeds.
        given()
            .contentType("application/json")
            .body("""{"refreshToken":"$rawToken"}""")
            .`when`()
            .post("/auth/refresh")
            .then()
            .statusCode(200)

        // The same token presented again is reuse: generic 401, session revoked.
        val error =
            given()
                .contentType("application/json")
                .body("""{"refreshToken":"$rawToken"}""")
                .`when`()
                .post("/auth/refresh")
                .then()
                .statusCode(401)
                .extract()
                .asString()

        assertTrue(error.contains("Invalid refresh token"))
        assertTrue(error.contains("Unauthorized"))
        assertFalse(error.contains(rawToken))
        assertFalse(error.contains(sha256(rawToken)))
        assertEquals(AuthSessionStatus.REVOKED, sessions.findById(session.id)?.status)
    }

    @Test
    fun `noncanonical subject and session claims are rejected before lookup`() {
        val session = seedActive(rawToken)
        val valid = user.id.toString()
        val sid = session.id.toString()
        for (bad in listOf("0-0-0-0-123", "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", "invalid", " $sid")) {
            for ((subject, id) in listOf(bad to sid, valid to bad)) {
                val jwt = TestTokenIssuer.sign(subject, user.email, setOf("USER"), id)
                given()
                    .auth()
                    .oauth2(jwt)
                    .get("/auth/session")
                    .then()
                    .statusCode(401)
                given()
                    .auth()
                    .oauth2(jwt)
                    .contentType("application/json")
                    .post("/auth/logout")
                    .then()
                    .statusCode(401)
            }
        }
        assertTrue(sessions.revokedIds.isEmpty())
    }

    @Test
    fun `signing failure consumes the old credential and closes the chain safely`() {
        val session = seedActive(rawToken)
        val logger = Logger.getLogger(AuthSessionResource::class.java.name)
        val events = mutableListOf<java.util.logging.LogRecord>()
        val capture =
            object : StreamHandler() {
                override fun publish(record: java.util.logging.LogRecord) {
                    events.add(record)
                }
            }
        logger.addHandler(capture)
        issuer.failure = IllegalStateException("synthetic-signing-failure $rawToken")
        val body = """{"refreshToken":"$rawToken"}"""
        try {
            val error =
                given()
                    .contentType("application/json")
                    .body(body)
                    .post("/auth/refresh")
                    .then()
                    .statusCode(500)
                    .header("Cache-Control", "no-store")
                    .header("Pragma", "no-cache")
                    .extract()
                    .`as`(Map::class.java)
            val expected =
                mapOf(
                    "title" to "Internal Server Error",
                    "detail" to "Session processing failed",
                    "status" to 500,
                )
            assertEquals(expected, error)
        } finally {
            issuer.failure = null
            logger.removeHandler(capture)
        }
        val event = events.single()
        assertEquals("Session processing failed", event.message)
        assertTrue(event.parameters.isNullOrEmpty())
        assertTrue(event.thrown == null)
        val stored = checkNotNull(sessions.findById(session.id))
        assertTrue(sha256(rawToken) in stored.usedTokenHashes)
        assertTrue(stored.currentTokenHash != sha256(rawToken))
        assertEquals(AuthSessionStatus.REVOKED, stored.status)
        given()
            .contentType("application/json")
            .body(body)
            .post("/auth/refresh")
            .then()
            .statusCode(401)
    }

    private fun seedActive(raw: String): AuthSession {
        val session =
            AuthSession.open(
                userId = user.id,
                currentTokenHash = sha256(raw),
                now = now,
                absoluteExpiresAt = now.plusSeconds(2_592_000L),
                idleExpiresAt = now.plusSeconds(604_800L),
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
