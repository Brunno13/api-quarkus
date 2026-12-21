package br.com.brunno.features.users.api

import br.com.brunno.support.ProfileStorageFailureTestProfile
import br.com.brunno.support.TestProfileUserRepository
import br.com.brunno.support.seedSelfAvatar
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
@TestProfile(ProfileStorageFailureTestProfile::class)
class ProfileStorageFailureTest {
    @Inject
    lateinit var repository: TestProfileUserRepository

    @BeforeEach
    fun resetState() {
        repository.reset()
    }

    private fun tokenFor(id: java.util.UUID): String =
        Jwt
            .issuer("api-quarkus")
            .subject(id.toString())
            .sign()

    private fun png(): ByteArray {
        val bytes = ByteArray(24)
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(bytes)
        bytes[11] = 13
        "IHDR".toByteArray().copyInto(bytes, 12)
        bytes[19] = 1
        bytes[23] = 1
        return bytes
    }

    @Test
    fun `upload fails with 500 when storage fails and profile stays without avatar`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .multiPart("file", "avatar.png", png(), "image/png")
            .`when`()
            .put("/profile/me/avatar")
            .then()
            .statusCode(500)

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
    fun `download fails with 500 when storage fails`() {
        repository.replaceUser(
            TestProfileUserRepository.SELF.copy(avatar = seedSelfAvatar()),
        )

        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .`when`()
            .get("/profile/me/avatar")
            .then()
            .statusCode(500)
    }

    @Test
    fun `delete clears reference even when storage deletion fails`() {
        repository.replaceUser(
            TestProfileUserRepository.SELF.copy(avatar = seedSelfAvatar()),
        )

        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .`when`()
            .delete("/profile/me/avatar")
            .then()
            .statusCode(204)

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
    fun `name update still works when storage is unavailable`() {
        given()
            .auth()
            .oauth2(tokenFor(TestProfileUserRepository.SELF_ID))
            .contentType("application/json")
            .body("""{"name":"Storage Down Name"}""")
            .`when`()
            .put("/profile/me")
            .then()
            .statusCode(200)
            .body("name", equalTo("Storage Down Name"))
    }
}
