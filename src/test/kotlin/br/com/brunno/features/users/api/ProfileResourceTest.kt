package br.com.brunno.features.users.api

import br.com.brunno.support.InMemoryAvatarStorage
import br.com.brunno.support.ProfileApiTestProfile
import br.com.brunno.support.TestProfileUserRepository
import br.com.brunno.support.png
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

    @Test
    fun `OpenAPI describes the binary upload download and request limit`() {
        val json =
            given()
                .accept("application/json")
                .get("/q/openapi")
                .then()
                .statusCode(200)
                .extract()
                .asString()
        val path =
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .readTree(json)
                .path("paths")
                .path("/profile/me/avatar")
        val upload = path.at("/put/requestBody/content/multipart~1form-data/schema")
        org.junit.jupiter.api.Assertions
            .assertEquals("binary", upload.at("/properties/file/format").asText())
        org.junit.jupiter.api.Assertions
            .assertTrue(path.at("/put/responses").has("413"))
        val download = path.at("/get/responses/200/content/image~1png/schema")
        org.junit.jupiter.api.Assertions
            .assertEquals("binary", download.path("format").asText())
    }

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
            .header("Cache-Control", equalTo("private, no-store"))
            .header("Pragma", equalTo("no-cache"))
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
    fun `name length is checked after trimming`() {
        val name = "a".repeat(100)
        val token = tokenFor(TestProfileUserRepository.SELF_ID)
        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body(mapOf("name" to " $name "))
            .put("/profile/me")
            .then()
            .statusCode(200)
            .body("name", equalTo(name))
        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body(mapOf("name" to name + "b"))
            .put("/profile/me")
            .then()
            .statusCode(400)
    }

    @Test
    fun `rejected uploads and other account removal preserve current bytes`() {
        val path = "/profile/me/avatar"
        val token = tokenFor(TestProfileUserRepository.SELF_ID)
        val original = png(3, 4)

        fun upload(bytes: ByteArray) =
            given()
                .auth()
                .oauth2(token)
                .multiPart("file", "photo.png", bytes, "image/png")
                .put(path)
                .then()
        upload(original).statusCode(200)
        upload(original.copyOf(24)).statusCode(400)
        upload(png(4097, 1)).statusCode(400)
        upload(original.copyOf(2 * 1024 * 1024 + 1)).statusCode(400)
        upload(original.copyOf(3 * 1024 * 1024 + 1)).statusCode(413)
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.OTHER_ID))
            .delete(path)
            .then()
            .statusCode(204)
        org.junit.jupiter.api.Assertions
            .assertArrayEquals(
                original,
                given()
                    .auth()
                    .oauth2(token)
                    .get(path)
                    .asByteArray(),
            )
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
