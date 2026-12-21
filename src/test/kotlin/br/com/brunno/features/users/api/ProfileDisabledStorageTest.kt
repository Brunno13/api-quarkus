package br.com.brunno.features.users.api

import br.com.brunno.support.ProfileApiTestProfile
import br.com.brunno.support.TestProfileUserRepository
import br.com.brunno.support.png
import br.com.brunno.support.seedSelfAvatar
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.junit.jupiter.api.Test

class DisabledStorageProfile : QuarkusTestProfile {
    override fun getConfigOverrides() = ProfileApiTestProfile().getConfigOverrides()

    override fun getEnabledAlternatives(): Set<Class<*>> = setOf(TestProfileUserRepository::class.java)
}

@QuarkusTest
@TestProfile(DisabledStorageProfile::class)
class ProfileDisabledStorageTest {
    @Inject
    lateinit var repository: TestProfileUserRepository

    @Test
    fun `disabled S3 returns 503 for stored photo and upload while profile remains editable`() {
        val account = TestProfileUserRepository.SELF
        repository.replaceUser(account.copy(avatar = seedSelfAvatar()))
        val token = Jwt.issuer("api-quarkus").subject(account.id.toString()).sign()
        val path = "/profile/me/avatar"
        given()
            .auth()
            .oauth2(token)
            .get(path)
            .then()
            .statusCode(503)
            .header("Cache-Control", equalTo("private, no-store"))
        given()
            .auth()
            .oauth2(token)
            .multiPart("file", "photo.png", png(), "image/png")
            .put(path)
            .then()
            .statusCode(503)
            .header("Pragma", equalTo("no-cache"))
        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body(mapOf("name" to "Renamed"))
            .put("/profile/me")
            .then()
            .statusCode(200)
            .body("name", equalTo("Renamed"))
            .header("Cache-Control", equalTo("private, no-store"))
        given()
            .auth()
            .oauth2(token)
            .delete(path)
            .then()
            .statusCode(204)
        given()
            .auth()
            .oauth2(token)
            .get(path)
            .then()
            .statusCode(404)
    }
}
