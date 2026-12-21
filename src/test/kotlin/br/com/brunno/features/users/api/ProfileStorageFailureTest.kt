package br.com.brunno.features.users.api

import br.com.brunno.support.ProfileStorageFailureTestProfile
import br.com.brunno.support.TestProfileUserRepository
import br.com.brunno.support.png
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
