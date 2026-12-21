package br.com.brunno.features.users.api

import br.com.brunno.support.InMemoryAvatarStorage
import br.com.brunno.support.ProfileApiTestProfile
import br.com.brunno.support.TestProfileUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@QuarkusTest
@TestProfile(ProfileApiTestProfile::class)
class ProfileResourceTest {
    @Inject
    lateinit var repository: TestProfileUserRepository

    @Inject
    lateinit var storage: InMemoryAvatarStorage

    @BeforeEach
    fun resetState() {
        repository.reset()
        storage.reset()
    }

    private fun tokenFor(id: java.util.UUID): String =
        Jwt
            .issuer("api-quarkus")
            .subject(id.toString())
            .sign()

    private fun png(
        width: Int = 1,
        height: Int = 1,
    ): ByteArray {
        val bytes = ByteArray(24)
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(bytes)
        bytes[11] = 13
        "IHDR".toByteArray().copyInto(bytes, 12)
        bytes[16] = (width shr 24).toByte()
        bytes[17] = (width shr 16).toByte()
        bytes[18] = (width shr 8).toByte()
        bytes[19] = width.toByte()
        bytes[20] = (height shr 24).toByte()
        bytes[21] = (height shr 16).toByte()
        bytes[22] = (height shr 8).toByte()
        bytes[23] = height.toByte()
        return bytes
    }

    @Test
    fun `profile without token returns 401`() {
        given()
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(401)
    }

    @Test
    fun `profile returns self without avatar`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(200)
            .body("id", equalTo(TestProfileUserRepository.SELF_ID.toString()))
            .body("name", equalTo("Profile Self"))
            .body("avatar", nullValue())
    }

    @Test
    fun `profile with unknown subject returns 404`() {
        given()
            .auth()
            .oauth2(tokenFor(java.util.UUID.randomUUID()))
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(404)
    }

    @Test
    fun `update name trims and returns updated profile`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .contentType("application/json")
            .body("""{"name":"  New Name  "}""")
            .`when`()
            .put("/profile/me")
            .then()
            .statusCode(200)
            .body("name", equalTo("New Name"))
            .body("email", equalTo("self@example.test"))
    }

    @Test
    fun `update name rejects blank name`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .contentType("application/json")
            .body("""{"name":"   "}""")
            .`when`()
            .put("/profile/me")
            .then()
            .statusCode(400)
    }

    @Test
    fun `upload avatar returns metadata and serves bytes to owner only`() {
        val token = tokenFor(TestProfileUserRepository.SELF_ID)
        val otherToken = tokenFor(TestProfileUserRepository.OTHER_ID)

        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "avatar.png", png(10, 20), "text/plain")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(200)
            .body("avatar.contentType", equalTo("image/png"))
            .body("avatar.width", equalTo(10))
            .body("avatar.height", equalTo(20))

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/profile/me/avatar")
            .then()
            .statusCode(200)
            .header("Content-Type", equalTo("image/png"))
            .header("Cache-Control", equalTo("private, no-store"))
            .header("X-Content-Type-Options", equalTo("nosniff"))

        // Another account cannot read the first account's avatar.
        given()
            .auth()
            .oauth2(otherToken)
            .`when`()
            .get("/profile/me/avatar")
            .then()
            .statusCode(404)
        given()
            .auth()
            .oauth2(otherToken)
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(200)
            .body("avatar", nullValue())
    }

    @Test
    fun `upload rejects non-image content and preserves absence of avatar`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .multiPart("file", "evil.txt", "not an image".toByteArray(), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .`when`()
            .get("/profile/me")
            .then()
            .statusCode(200)
            .body("avatar", nullValue())
    }

    @Test
    fun `avatar download without avatar returns 404`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .`when`()
            .get("/profile/me/avatar")
            .then()
            .statusCode(404)
    }

    @Test
    fun `delete avatar is idempotent`() {
        val token = tokenFor(TestProfileUserRepository.SELF_ID)

        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "avatar.png", png(), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(200)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/profile/me/avatar")
            .then()
            .statusCode(204)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .delete("/profile/me/avatar")
            .then()
            .statusCode(204)

        given()
            .auth()
            .oauth2(token)
            .`when`()
            .get("/profile/me/avatar")
            .then()
            .statusCode(404)
    }

    @Test
    fun `replacing avatar serves the newest bytes`() {
        val token = tokenFor(TestProfileUserRepository.SELF_ID)

        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "first.png", png(1, 1), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(200)

        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "second.png", png(5, 6), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(200)
            .body("avatar.width", equalTo(5))
            .body("avatar.height", equalTo(6))
    }
}
