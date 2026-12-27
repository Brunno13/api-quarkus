package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.application.FeatureSummarySource
import br.com.brunno.support.InMemoryFeatureDefinitionRepository
import br.com.brunno.support.InMemoryFeatureGroupRepository
import br.com.brunno.support.InMemoryFeatureSummaryRepository
import br.com.brunno.support.InMemoryFeatureSummarySource
import br.com.brunno.support.InMemoryUserFeaturePermissionRepository
import br.com.brunno.support.ModulesApiTestProfile
import br.com.brunno.support.TestProfileUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.hasSize
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@QuarkusTest
@TestProfile(ModulesApiTestProfile::class)
class AppAndAdminModulesResourceTest {
    @Inject lateinit var groups: InMemoryFeatureGroupRepository

    @Inject lateinit var features: InMemoryFeatureDefinitionRepository

    @Inject lateinit var permissions: InMemoryUserFeaturePermissionRepository

    @Inject lateinit var summaries: InMemoryFeatureSummaryRepository

    @Inject lateinit var summarySource: InMemoryFeatureSummarySource

    private val adminId = TestProfileUserRepository.OTHER_ID
    private val userId = TestProfileUserRepository.SELF_ID
    private val unknownUserId = UUID.fromString("00000000-0000-0000-0000-000000000999")

    @BeforeEach
    fun resetAll() {
        groups.reset()
        features.reset()
        permissions.reset()
        summaries.reset()
        summarySource.reset()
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

    private fun seedCatalog(adminToken: String) {
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"title":"Dia a dia","description":"Rotina","order":1,"enabled":true}""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","title":"Tarefas","description":"Rotina diária","icon":"tasks",""" +
                    """"order":1,"enabled":true,"minAppVersion":"2.0.0","showOnHome":true,"homeOrder":1,""" +
                    """"homeActionLabel":"Ver tudo","accessMode":"ALL_AUTHENTICATED"}""",
            ).put("/admin/features/tasks")
            .then()
            .statusCode(200)
        putReports(adminToken, enabled = true)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"schemaVersion":1,"badgeCount":3,"badgeTone":"primary","summary":{"todayCount":3}}""")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(200)
    }

    private fun putReports(
        adminToken: String,
        enabled: Boolean,
    ) {
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","title":"Relatórios","description":"KPIs","icon":"chart",""" +
                    """"order":2,"enabled":$enabled,"minAppVersion":"1.2.0","showOnHome":true,"homeOrder":2,""" +
                    """"homeActionLabel":"Detalhes","accessMode":"RESTRICTED"}""",
            ).put("/admin/features/reports")
            .then()
            .statusCode(200)
    }

    @Test
    fun `menu enforces auth, admin RBAC, visibility, ordering, minAppVersion and badge`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")

        given().get("/app/menu").then().statusCode(401)
        given().get("/app/home").then().statusCode(401)
        given()
            .auth()
            .oauth2(userToken)
            .contentType("application/json")
            .body("""{"title":"Dia a dia","order":1,"enabled":true}""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(403)

        seedCatalog(adminToken)

        given()
            .auth()
            .oauth2(userToken)
            .get("/app/menu")
            .then()
            .statusCode(200)
            .header("Cache-Control", equalTo("private, no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body("groups", hasSize<Any>(1))
            .body("groups[0].items", hasSize<Any>(1))
            .body("groups[0].items[0].featureId", equalTo("tasks"))
            .body("groups[0].items[0].minAppVersion", equalTo("2.0.0"))
            .body("groups[0].items[0].badgeCount", equalTo(3))
            .body("groups[0].items[0].badgeTone", equalTo("primary"))
    }

    @Test
    fun `RequiresFeature enforces access denied and disabled errors in real time`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedCatalog(adminToken)

        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports")
            .then()
            .statusCode(403)
            .header("Cache-Control", equalTo("private, no-store"))
            .body("code", equalTo("FEATURE_ACCESS_DENIED"))
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home/reports")
            .then()
            .statusCode(403)
            .body("code", equalTo("FEATURE_ACCESS_DENIED"))
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports")
            .then()
            .statusCode(200)
            .header("Cache-Control", equalTo("private, no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body("status", equalTo("ok"))

        putReports(adminToken, enabled = false)
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports")
            .then()
            .statusCode(403)
            .header("Cache-Control", equalTo("private, no-store"))
            .body("code", equalTo("FEATURE_DISABLED"))
    }

    @Test
    fun `RequiresFeature blocks disabled parent group and fails closed with 500`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedCatalog(adminToken)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports")
            .then()
            .statusCode(200)

        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"title":"Dia a dia","order":1,"enabled":false}""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports")
            .then()
            .statusCode(403)
            .body("code", equalTo("FEATURE_DISABLED"))

        features.failOnRead = true
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports")
            .then()
            .statusCode(500)
            .header("Cache-Control", equalTo("private, no-store"))
    }

    @Test
    fun `admin endpoints validate input and return 400, 404 and 409 properly`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        seedCatalog(adminToken)

        given()
            .auth()
            .oauth2(adminToken)
            .delete("/admin/feature-groups/daily")
            .then()
            .statusCode(409)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$unknownUserId/features/reports")
            .then()
            .statusCode(404)
        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/nonexistent")
            .then()
            .statusCode(404)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(400)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"schemaVersion":1,"summary":{"${"$"}where":"1"}}""")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(400)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"title":""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(400)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"schemaVersion":1,"badgeCount":null,"badgeTone":"success","summary":{"ok":true}}""")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(200)
            .body("badgeTone", nullValue())
            .body("updatedAt", org.hamcrest.Matchers.matchesRegex("\\d{4}-\\d{2}-\\d{2}T.*Z"))
    }

    @Test
    fun `RequiresFeature enforces both class and method annotations`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedCatalog(adminToken)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","title":"Exportar","description":"CSV","icon":"folder",""" +
                    """"order":3,"enabled":true,"minAppVersion":"1.0.0","accessMode":"RESTRICTED"}""",
            ).put("/admin/features/reports-export")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports-export")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports/export")
            .then()
            .statusCode(200)

        // Disabling the class-level parent feature must block the method-level sub-feature.
        putReports(adminToken, enabled = false)
        given()
            .auth()
            .oauth2(userToken)
            .get("/test-features/reports/export")
            .then()
            .statusCode(403)
            .body("code", equalTo("FEATURE_DISABLED"))
    }

    @Test
    fun `home single returns 404 when showOnHome is false and OK with null summary when empty`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedCatalog(adminToken)

        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","title":"Ajuda","description":"Menu only","icon":"help",""" +
                    """"order":3,"enabled":true,"minAppVersion":"1.0.0","showOnHome":false}""",
            ).put("/admin/features/help")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home/help")
            .then()
            .statusCode(404)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home/reports")
            .then()
            .statusCode(200)
            .body("status", equalTo("OK"))
            .body("summary", nullValue())
    }

    @Test
    fun `Home isolates failing widget and supports live retry`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedCatalog(adminToken)
        given()
            .auth()
            .oauth2(adminToken)
            .put("/admin/users/$userId/features/reports")
            .then()
            .statusCode(200)

        summarySource.failFor("reports")
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home")
            .then()
            .statusCode(200)
            .body("widgets", hasSize<Any>(2))
            .body("widgets[0].status", equalTo("OK"))
            .body("widgets[1].status", equalTo("UNAVAILABLE"))
            .body("widgets[1].summary", nullValue())

        summarySource.reset()
        val snap =
            FeatureSummarySource.LiveSummary(
                1,
                1,
                "neutral",
                Instant.parse("2026-12-27T18:00:00Z"),
                mapOf("value" to 75),
            )
        summarySource.putLive("reports", snap)
        given()
            .auth()
            .oauth2(userToken)
            .get("/app/home/reports")
            .then()
            .statusCode(200)
            .body("status", equalTo("OK"))
            .body("summary.value", equalTo(75))
    }

    @Test
    fun `OpenAPI exposes app menu, home and admin module endpoints`() {
        val json =
            given()
                .accept("application/json")
                .get("/q/openapi")
                .then()
                .statusCode(200)
                .extract()
                .asString()
        val paths =
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .readTree(json)
                .path("paths")
        assertTrue(paths.has("/app/menu"))
        assertTrue(paths.has("/app/home"))
        assertTrue(paths.has("/app/home/{featureId}"))
        assertTrue(paths.has("/admin/feature-groups/{groupId}"))
        assertTrue(paths.has("/admin/features/{featureId}"))
        assertTrue(paths.has("/admin/users/{userId}/features/{featureId}"))
        assertTrue(paths.has("/admin/features/{featureId}/summaries/{userId}"))
    }
}
