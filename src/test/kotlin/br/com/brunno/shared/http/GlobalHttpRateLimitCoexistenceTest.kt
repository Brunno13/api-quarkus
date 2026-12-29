package br.com.brunno.shared.http

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.support.InMemoryFeatureDefinitionRepository
import br.com.brunno.support.InMemoryFeatureGroupRepository
import br.com.brunno.support.InMemoryFeatureSummaryRepository
import br.com.brunno.support.InMemoryFeatureSummarySource
import br.com.brunno.support.InMemoryI18nMessageRepository
import br.com.brunno.support.InMemoryUserFeaturePermissionRepository
import br.com.brunno.support.TestAuthSessionRepository
import br.com.brunno.support.TestTokenIssuer
import br.com.brunno.support.TestUserRepository
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import jakarta.inject.Inject
import org.hamcrest.Matchers.equalTo
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.Instant

/**
 * Combines AQK-26 active sessions, AQK-28 feature gates and AQK-29 global HTTP
 * rate limiting in one test profile to prove exact execution order.
 */
class GlobalRateLimitCoexistenceTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.auth.sessions.enabled" to "true",
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
            "app.http.rate-limit.enabled" to "true",
            "app.http.rate-limit.read.user.max-requests" to "1",
            "app.http.rate-limit.read.user.window-seconds" to "60",
            "app.http.rate-limit.read.ip.max-requests" to "20",
            "app.http.rate-limit.read.ip.window-seconds" to "60",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestUserRepository::class.java,
            TestAuthSessionRepository::class.java,
            TestTokenIssuer::class.java,
            InMemoryFeatureGroupRepository::class.java,
            InMemoryFeatureDefinitionRepository::class.java,
            InMemoryUserFeaturePermissionRepository::class.java,
            InMemoryFeatureSummaryRepository::class.java,
            InMemoryFeatureSummarySource::class.java,
            InMemoryI18nMessageRepository::class.java,
        )
}

@QuarkusTest
@TestProfile(GlobalRateLimitCoexistenceTestProfile::class)
class GlobalHttpRateLimitCoexistenceTest {
    @Inject lateinit var runtime: GlobalHttpRateLimitRuntime

    @Inject lateinit var sessions: TestAuthSessionRepository

    @Inject lateinit var groups: InMemoryFeatureGroupRepository

    @Inject lateinit var features: InMemoryFeatureDefinitionRepository

    @Inject lateinit var permissions: InMemoryUserFeaturePermissionRepository

    private val user = TestUserRepository.EXISTING_USER
    private val now = Instant.now()

    @BeforeEach
    fun resetAll() {
        runtime.limiter.reset()
        sessions.clear()
        groups.reset()
        features.reset()
        permissions.reset()
    }

    private fun openSessionJwt(tokenSeed: String): Pair<AuthSession, String> {
        val hash =
            MessageDigest
                .getInstance("SHA-256")
                .digest(tokenSeed.toByteArray())
                .joinToString("") { "%02x".format(it) }
        val session =
            AuthSession.open(
                userId = user.id,
                currentTokenHash = hash,
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
            )
        sessions.seed(session)
        val jwt = TestTokenIssuer.sign(user.id.toString(), user.email, setOf("USER"), sid = session.id.toString())
        return session to jwt
    }

    @Test
    fun `SESSION_REVOKED runs before global rate limit without consuming user quota`() {
        val (revoked, revokedJwt) = openSessionJwt("revoked-session-seed-1")
        sessions.revokeIfActive(revoked.id, now)

        // Revoked session is always rejected with 401 SESSION_REVOKED before the 1/min user quota.
        repeat(3) {
            given()
                .auth()
                .oauth2(revokedJwt)
                .get("/app/menu")
                .then()
                .statusCode(401)
                .body("code", equalTo("SESSION_REVOKED"))
        }

        // An active session for the same user still has its full 1/min quota untouched.
        val (_, activeJwt) = openSessionJwt("active-session-seed-2")
        given()
            .auth()
            .oauth2(activeJwt)
            .get("/app/menu")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(activeJwt)
            .get("/app/menu")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
    }

    @Test
    fun `global rate limit coexists with RequiresFeature gate`() {
        groups.save(FeatureGroup("daily", "group.daily.title", order = 1, enabled = true))
        features.save(
            FeatureDefinition(
                id = "reports",
                groupId = "daily",
                titleKey = "feature.reports.title",
                descriptionKey = "feature.reports.desc",
                icon = "chart",
                order = 1,
                enabled = true,
                accessMode = FeatureAccessMode.RESTRICTED,
            ),
        )
        val (_, activeJwt) = openSessionJwt("feature-session-seed-3")

        // 1st request passes rate limit and hits @RequiresFeature -> 403 FEATURE_ACCESS_DENIED.
        given()
            .auth()
            .oauth2(activeJwt)
            .get("/test-features/reports")
            .then()
            .statusCode(403)
            .body("code", equalTo("FEATURE_ACCESS_DENIED"))

        // 2nd request is blocked by the global 1/min user rate limit before hitting @RequiresFeature.
        given()
            .auth()
            .oauth2(activeJwt)
            .header("Accept-Language", "pt-BR")
            .get("/test-features/reports")
            .then()
            .statusCode(429)
            .header("Content-Language", equalTo("pt-BR"))
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
            .body("detail", equalTo("Muitas requisições"))
    }
}
