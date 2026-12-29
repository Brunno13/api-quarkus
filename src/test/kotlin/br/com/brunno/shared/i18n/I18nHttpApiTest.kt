package br.com.brunno.shared.i18n

import br.com.brunno.support.InMemoryI18nMessageRepository
import br.com.brunno.support.ModulesApiTestProfile
import br.com.brunno.support.TestProfileUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import jakarta.inject.Inject
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.containsStringIgnoringCase
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

@QuarkusTest
@TestProfile(ModulesApiTestProfile::class)
class I18nHttpApiTest {
    @Inject lateinit var i18nRepo: InMemoryI18nMessageRepository

    @Inject lateinit var i18nService: I18nService

    private val adminId = TestProfileUserRepository.OTHER_ID
    private val userId = TestProfileUserRepository.SELF_ID

    @BeforeEach
    fun reset() {
        i18nRepo.reset()
        i18nService.refreshCacheFromDatabase()
    }

    private fun tokenFor(
        id: UUID,
        role: String,
    ): String =
        Jwt
            .issuer("api-quarkus")
            .subject(id.toString())
            .groups(setOf(role))
            .sign()

    @Test
    fun `negotiates Accept-Language, translates ApiErrorResponse detail and emits Vary and Content-Language`() {
        val userToken = tokenFor(userId, "USER")

        // Default (no Accept-Language) -> en.
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home/nonexistent")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("en"))
            .header("Vary", containsStringIgnoringCase("Accept-Language"))
            .body("code", equalTo("FEATURE_DISABLED"))
            .body("detail", equalTo("This feature is currently unavailable"))
            .body(not(containsString("detailKey")))

        // pt-BR -> localized detail with fixed machine code.
        given()
            .auth()
            .oauth2(userToken)
            .header("Accept-Language", "pt-BR,en;q=0.5")
            .get("/app/home/nonexistent")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("pt-BR"))
            .header("Vary", containsStringIgnoringCase("Accept-Language"))
            .body("code", equalTo("FEATURE_DISABLED"))
            .body("detail", equalTo("Esta funcionalidade está indisponível no momento"))

        // Base language pt -> pt-BR.
        given()
            .auth()
            .oauth2(userToken)
            .header("Accept-Language", "pt")
            .get("/app/home/nonexistent")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("pt-BR"))
            .body("detail", equalTo("Esta funcionalidade está indisponível no momento"))

        // Unsupported language -> falls back to en.
        given()
            .auth()
            .oauth2(userToken)
            .header("Accept-Language", "ja-JP")
            .get("/app/home/nonexistent")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("en"))
            .body("detail", equalTo("This feature is currently unavailable"))
    }

    @Test
    fun `ADMIN i18n endpoints enforce RBAC, validation, immediate cache update and delete`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")

        given()
            .auth()
            .oauth2(userToken)
            .get("/admin/i18n")
            .then()
            .statusCode(403)
        val invalidPayloads =
            listOf(
                """{"translations":{"pt-BR":"Sem ingles"}}""",
                """{"translations":{"en":null}}""",
                """{"translations":null}""",
            )
        for (payload in invalidPayloads) {
            given()
                .auth()
                .oauth2(adminToken)
                .contentType("application/json")
                .body(payload)
                .put("/admin/i18n/custom.invalid.payload")
                .then()
                .statusCode(400)
        }
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"translations":{"en":"Hello","pt-BR":"Ola"}}""")
            .put("/admin/i18n/custom.greeting.text")
            .then()
            .statusCode(200)
            .header("Cache-Control", equalTo("private, no-store"))
            .body("key", equalTo("custom.greeting.text"))
        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n/custom.greeting.text")
            .then()
            .statusCode(200)
            .body("translations.pt-BR", equalTo("Ola"))
        given()
            .auth()
            .oauth2(adminToken)
            .delete("/admin/i18n/custom.greeting.text")
            .then()
            .statusCode(204)
        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n/custom.greeting.text")
            .then()
            .statusCode(404)
    }

    @Test
    fun `updating a system key invalidates cache immediately and keeps delete protected`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")

        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"translations":{"en":"Temporarily off","pt-BR":"Temporariamente desativado"}}""")
            .put("/admin/i18n/${MessageKeys.ERROR_FEATURE_DISABLED}")
            .then()
            .statusCode(200)
            .body("system", equalTo(true))
        given()
            .auth()
            .oauth2(userToken)
            .header("Accept-Language", "pt-BR")
            .get("/app/home/nonexistent")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("pt-BR"))
            .body("detail", equalTo("Temporariamente desativado"))
        given()
            .auth()
            .oauth2(adminToken)
            .delete("/admin/i18n/${MessageKeys.ERROR_FEATURE_DISABLED}")
            .then()
            .statusCode(409)
    }
}
