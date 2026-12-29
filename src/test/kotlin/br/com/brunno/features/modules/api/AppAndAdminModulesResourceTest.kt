package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.application.FeatureSummarySource
import br.com.brunno.support.InMemoryFeatureDefinitionRepository
import br.com.brunno.support.InMemoryFeatureGroupRepository
import br.com.brunno.support.InMemoryFeatureSummaryRepository
import br.com.brunno.support.InMemoryFeatureSummarySource
import br.com.brunno.support.InMemoryI18nMessageRepository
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
import org.hamcrest.Matchers.matchesRegex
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

    @Inject lateinit var i18nRepo: InMemoryI18nMessageRepository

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
        i18nRepo.reset()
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

    private fun putKey(
        adminToken: String,
        key: String,
        en: String,
        ptBr: String,
    ) {
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"translations":{"en":"$en","pt-BR":"$ptBr"}}""")
            .put("/admin/i18n/$key")
            .then()
            .statusCode(200)
    }

    private fun seedCatalog(adminToken: String) {
        putKey(adminToken, "group.daily.title", "Daily", "Dia a dia")
        putKey(adminToken, "group.daily.desc", "Daily routine", "Rotina")
        putKey(adminToken, "feature.tasks.title", "Tasks", "Tarefas")
        putKey(adminToken, "feature.tasks.desc", "Daily tasks", "Rotina diária")
        putKey(adminToken, "feature.tasks.action", "View all", "Ver tudo")
        putKey(adminToken, "feature.reports.title", "Reports", "Relatórios")
        putKey(adminToken, "feature.reports.desc", "KPIs", "Indicadores")
        putKey(adminToken, "feature.reports.action", "Details", "Detalhes")
        putKey(adminToken, "feature.help.title", "Help", "Ajuda")
        putKey(adminToken, "feature.help.desc", "Menu only", "Apenas menu")
        putKey(adminToken, "feature.export.title", "Export", "Exportar")
        putKey(adminToken, "feature.export.desc", "CSV export", "Exportar CSV")

        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"titleKey":"group.daily.title","descriptionKey":"group.daily.desc","order":1,"enabled":true}""",
            ).put("/admin/feature-groups/daily")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","titleKey":"feature.tasks.title","descriptionKey":"feature.tasks.desc",""" +
                    """"icon":"tasks","order":1,"enabled":true,"minAppVersion":"2.0.0","showOnHome":true,""" +
                    """"homeOrder":1,"homeActionLabelKey":"feature.tasks.action","accessMode":"ALL_AUTHENTICATED"}""",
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
                """{"groupId":"daily","titleKey":"feature.reports.title","descriptionKey":"feature.reports.desc",""" +
                    """"icon":"chart","order":2,"enabled":$enabled,"minAppVersion":"1.2.0","showOnHome":true,""" +
                    """"homeOrder":2,"homeActionLabelKey":"feature.reports.action","accessMode":"RESTRICTED"}""",
            ).put("/admin/features/reports")
            .then()
            .statusCode(200)
    }

    @Test
    fun `menu enforces auth, admin RBAC, visibility, ordering, minAppVersion, badge and Accept-Language`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")

        given().get("/app/menu").then().statusCode(401)
        given().get("/app/home").then().statusCode(401)
        given()
            .auth()
            .oauth2(userToken)
            .contentType("application/json")
            .body("""{"titleKey":"group.daily.title","order":1,"enabled":true}""")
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
            .header("Content-Language", equalTo("en"))
            .body("groups", hasSize<Any>(1))
            .body("groups[0].title", equalTo("Daily"))
            .body("groups[0].items", hasSize<Any>(1))
            .body("groups[0].items[0].featureId", equalTo("tasks"))
            .body("groups[0].items[0].title", equalTo("Tasks"))
            .body("groups[0].items[0].minAppVersion", equalTo("2.0.0"))
            .body("groups[0].items[0].badgeCount", equalTo(3))
            .body("groups[0].items[0].badgeTone", equalTo("primary"))

        given()
            .auth()
            .oauth2(userToken)
            .header("Accept-Language", "pt-BR")
            .get("/app/menu")
            .then()
            .statusCode(200)
            .header("Content-Language", equalTo("pt-BR"))
            .body("groups[0].title", equalTo("Dia a dia"))
            .body("groups[0].items[0].title", equalTo("Tarefas"))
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
            .header("Accept-Language", "pt-BR")
            .get("/app/home/reports")
            .then()
            .statusCode(403)
            .header("Content-Language", equalTo("pt-BR"))
            .body("code", equalTo("FEATURE_ACCESS_DENIED"))
            .body("detail", equalTo("Acesso a esta funcionalidade não permitido"))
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
            .body("""{"titleKey":"group.daily.title","order":1,"enabled":false}""")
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
    fun `admin endpoints validate input, i18n keys and return 400, 404 and 409 properly`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        seedCatalog(adminToken)

        asAdmin(adminToken).delete("/admin/feature-groups/daily").then().statusCode(409)
        asAdmin(adminToken).delete("/admin/i18n/group.daily.title").then().statusCode(409)
        asAdmin(adminToken)
            .contentType("application/json")
            .body("""{"titleKey":"missing.group.title","order":1,"enabled":true}""")
            .put("/admin/feature-groups/missing")
            .then()
            .statusCode(400)
        asAdmin(adminToken).put("/admin/users/$unknownUserId/features/reports").then().statusCode(404)
        asAdmin(adminToken).get("/admin/features/nonexistent").then().statusCode(404)
        asAdmin(adminToken)
            .contentType("application/json")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(400)
        asAdmin(adminToken)
            .contentType("application/json")
            .body("""{"titleKey":""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(400)
        asAdmin(adminToken)
            .contentType("application/json")
            .body("""{"schemaVersion":1,"badgeCount":null,"badgeTone":"success","summary":{"ok":true}}""")
            .put("/admin/features/tasks/summaries/$userId")
            .then()
            .statusCode(200)
            .body("badgeTone", nullValue())
            .body("updatedAt", matchesRegex("\\d{4}-\\d{2}-\\d{2}T.*Z"))
    }

    private fun asAdmin(token: String) = given().auth().oauth2(token)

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
                """{"groupId":"daily","titleKey":"feature.export.title","descriptionKey":"feature.export.desc",""" +
                    """"icon":"folder","order":3,"enabled":true,"minAppVersion":"1.0.0","accessMode":"RESTRICTED"}""",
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
                """{"groupId":"daily","titleKey":"feature.help.title","descriptionKey":"feature.help.desc",""" +
                    """"icon":"help","order":3,"enabled":true,"minAppVersion":"1.0.0","showOnHome":false}""",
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
            .header("Accept-Language", "pt-BR")
            .get("/app/home/reports")
            .then()
            .statusCode(200)
            .body("status", equalTo("OK"))
            .body("title", equalTo("Relatórios"))
            .body("actionLabel", equalTo("Detalhes"))
            .body("summary.value", equalTo(75))
    }

    @Test
    fun `OpenAPI exposes app menu, home, admin module and admin i18n endpoints`() {
        val body =
            given()
                .get("/q/openapi?format=json")
                .then()
                .statusCode(200)
                .extract()
                .body()
                .asString()
        val paths =
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .readTree(body)
                .required("paths")
        assertTrue(paths.has("/app/menu"))
        assertTrue(paths.has("/app/home"))
        assertTrue(paths.has("/app/home/{featureId}"))
        assertTrue(paths.has("/admin/feature-groups"))
        assertTrue(paths.has("/admin/features"))
        assertTrue(paths.has("/admin/users/{userId}/features"))
        assertTrue(paths.has("/admin/features/{featureId}/summaries/{userId}"))
        assertTrue(paths.has("/admin/i18n"))
        assertTrue(paths.has("/admin/i18n/{key}"))
    }
}
