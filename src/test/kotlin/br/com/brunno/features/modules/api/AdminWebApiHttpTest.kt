package br.com.brunno.features.modules.api

import br.com.brunno.support.InMemoryFeatureDefinitionRepository
import br.com.brunno.support.InMemoryFeatureGroupRepository
import br.com.brunno.support.InMemoryFeatureSummaryRepository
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

@QuarkusTest
@TestProfile(ModulesApiTestProfile::class)
class AdminWebApiHttpTest {
    @Inject lateinit var groups: InMemoryFeatureGroupRepository

    @Inject lateinit var features: InMemoryFeatureDefinitionRepository

    @Inject lateinit var permissions: InMemoryUserFeaturePermissionRepository

    @Inject lateinit var summaries: InMemoryFeatureSummaryRepository

    @Inject lateinit var i18nRepo: InMemoryI18nMessageRepository

    private val adminId = TestProfileUserRepository.OTHER_ID
    private val userId = TestProfileUserRepository.SELF_ID

    @BeforeEach
    fun resetAll() {
        groups.reset()
        features.reset()
        permissions.reset()
        summaries.reset()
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

    private fun seedReportsCatalog(adminToken: String) {
        putKey(adminToken, "group.daily.title", "Daily", "Dia a dia")
        putKey(adminToken, "group.daily.desc", "Daily routine", "Rotina")
        putKey(adminToken, "feature.reports.title", "Reports", "Relatórios")
        putKey(adminToken, "feature.reports.desc", "KPIs", "Indicadores")
        putKey(adminToken, "feature.reports.action", "Details", "Detalhes")

        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body("""{"titleKey":"group.daily.title","descriptionKey":"group.daily.desc","order":1,"enabled":true}""")
            .put("/admin/feature-groups/daily")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(adminToken)
            .contentType("application/json")
            .body(
                """{"groupId":"daily","titleKey":"feature.reports.title","descriptionKey":"feature.reports.desc",""" +
                    """"icon":"chart","order":1,"enabled":true,"minAppVersion":"1.0.0","showOnHome":true,""" +
                    """"homeOrder":1,"homeActionLabelKey":"feature.reports.action","accessMode":"RESTRICTED"}""",
            ).put("/admin/features/reports")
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
            .contentType("application/json")
            .body("""{"schemaVersion":1,"badgeCount":4,"badgeTone":"primary","summary":{"kpi":42}}""")
            .put("/admin/features/reports/summaries/$userId")
            .then()
            .statusCode(200)
            .body("userName", equalTo("Profile Self"))
            .body("userEmail", equalTo("self@example.test"))
    }

    @Test
    fun `enriched catalog and permissions work over HTTP`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        seedReportsCatalog(adminToken)

        given()
            .auth()
            .oauth2(adminToken)
            .header("Accept-Language", "pt-BR")
            .get("/admin/feature-groups")
            .then()
            .statusCode(200)
            .header("Cache-Control", equalTo("private, no-store"))
            .body("[0].featureCount", equalTo(1))
            .body("[0].title", equalTo("Dia a dia"))

        given()
            .auth()
            .oauth2(adminToken)
            .header("Accept-Language", "pt-BR")
            .get("/admin/features")
            .then()
            .statusCode(200)
            .body("[0].restrictedUsersCount", equalTo(1))
            .body("[0].summariesCount", equalTo(1))
            .body("[0].title", equalTo("Relatórios"))

        given()
            .auth()
            .oauth2(adminToken)
            .header("Accept-Language", "pt-BR")
            .get("/admin/features/reports")
            .then()
            .statusCode(200)
            .body("restrictedUsersCount", equalTo(1))
            .body("summariesCount", equalTo(1))
            .body("title", equalTo("Relatórios"))
            .body("homeActionLabel", equalTo("Detalhes"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/users/$userId/features")
            .then()
            .statusCode(200)
            .body("featureIds", hasSize<Any>(1))
            .body("permissions[0].grantedByName", equalTo("Profile Other"))
    }

    @Test
    fun `paginated feature users and summaries work over HTTP`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        seedReportsCatalog(adminToken)

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/reports/users?page=0&size=20&q=self")
            .then()
            .statusCode(200)
            .body("totalItems", equalTo(1))
            .body("items[0].userEmail", equalTo("self@example.test"))
            .body("items[0].grantedByName", equalTo("Profile Other"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/reports/users?page=0&size=101")
            .then()
            .statusCode(400)
            .body("detail", equalTo("Invalid pagination parameters"))

        given()
            .auth()
            .oauth2(adminToken)
            .queryParam("q", "bad\u0000query")
            .get("/admin/features/reports/users")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/unknown/users")
            .then()
            .statusCode(404)

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/reports/summaries?page=0&size=20")
            .then()
            .statusCode(200)
            .body("totalItems", equalTo(1))
            .body("items[0].userName", equalTo("Profile Self"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/reports/summaries/$userId")
            .then()
            .statusCode(200)
            .body("userEmail", equalTo("self@example.test"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/features/reports/summaries/$adminId")
            .then()
            .statusCode(404)
    }

    @Test
    fun `i18n pagination, usage references and overview RBAC work over HTTP`() {
        val adminToken = tokenFor(adminId, "ADMIN")
        val userToken = tokenFor(userId, "USER")
        seedReportsCatalog(adminToken)

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n?page=0&size=2&prefix=feature.reports&system=false&q=kpi")
            .then()
            .statusCode(200)
            .body("totalItems", equalTo(1))
            .body("items[0].key", equalTo("feature.reports.desc"))
            .body("items[0].usageCount", equalTo(1))
            .body("items[0].updatedByName", equalTo("Profile Other"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n/group.daily.title")
            .then()
            .statusCode(200)
            .body("usageCount", equalTo(1))
            .body("usedBy[0].type", equalTo("FEATURE_GROUP"))
            .body("usedBy[0].id", equalTo("daily"))

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n?system=maybe")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(adminToken)
            .get("/admin/i18n?page=0&size=101")
            .then()
            .statusCode(400)
            .body("detail", equalTo("Invalid pagination parameters"))

        given()
            .auth()
            .oauth2(adminToken)
            .queryParam("q", "bad\u0000term")
            .get("/admin/i18n")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(userToken)
            .get("/admin/system/overview")
            .then()
            .statusCode(403)
    }
}
