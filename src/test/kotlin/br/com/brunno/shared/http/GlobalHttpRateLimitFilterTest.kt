package br.com.brunno.shared.http

import io.quarkus.security.Authenticated
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import jakarta.inject.Inject
import jakarta.ws.rs.GET
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.notNullValue
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

class GlobalHttpRateLimitTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "mp.jwt.verify.issuer" to "api-quarkus",
            "app.http.rate-limit.enabled" to "true",
            "app.http.rate-limit.read.user.max-requests" to "2",
            "app.http.rate-limit.read.user.window-seconds" to "60",
            "app.http.rate-limit.read.ip.max-requests" to "6",
            "app.http.rate-limit.read.ip.window-seconds" to "60",
            "app.http.rate-limit.write.user.max-requests" to "1",
            "app.http.rate-limit.write.user.window-seconds" to "60",
            "app.http.rate-limit.write.ip.max-requests" to "3",
            "app.http.rate-limit.write.ip.window-seconds" to "60",
            "app.http.rate-limit.max-buckets" to "500",
        )
}

/** Test-only endpoints exercising global defaults and additive `@RateLimit` overrides. */
@Path("/test-rate-limit")
@Produces(MediaType.APPLICATION_JSON)
class TestRateLimitResource {
    @GET
    @Path("/read")
    fun read(): Map<String, String> = mapOf("ok" to "read")

    @GET
    @Path("/protected")
    @Authenticated
    fun protectedRead(): Map<String, String> = mapOf("ok" to "protected")

    @POST
    @Path("/write")
    fun write(): Map<String, String> = mapOf("ok" to "write")

    @GET
    @Path("/strict")
    @RateLimit(maxRequests = 1, windowSeconds = 60)
    fun strict(): Map<String, String> = mapOf("ok" to "strict")

    @GET
    @Path("/relaxed")
    @RateLimit(maxRequests = 100, windowSeconds = 60)
    fun relaxed(): Map<String, String> = mapOf("ok" to "relaxed")

    @GET
    @Path("/invalid")
    @RateLimit(maxRequests = 0, windowSeconds = 60)
    fun invalid(): Map<String, String> = mapOf("ok" to "never")
}

/** Test-only resource verifying class-level `@RateLimit` sharing and class+method composition. */
@Path("/test-rate-limit-class")
@RateLimit(maxRequests = 2, windowSeconds = 60)
@Produces(MediaType.APPLICATION_JSON)
class TestClassRateLimitedResource {
    @GET
    @Path("/first")
    fun first(): Map<String, String> = mapOf("ok" to "first")

    @GET
    @Path("/second")
    fun second(): Map<String, String> = mapOf("ok" to "second")

    @GET
    @Path("/tight")
    @RateLimit(maxRequests = 1, windowSeconds = 60)
    fun tight(): Map<String, String> = mapOf("ok" to "tight")
}

@QuarkusTest
@TestProfile(GlobalHttpRateLimitTestProfile::class)
class GlobalHttpRateLimitFilterTest {
    @Inject
    lateinit var runtime: GlobalHttpRateLimitRuntime

    private val userA = UUID.fromString("00000000-0000-0000-0000-000000000a01")
    private val userB = UUID.fromString("00000000-0000-0000-0000-000000000a02")
    private val userC = UUID.fromString("00000000-0000-0000-0000-000000000a03")
    private val userD = UUID.fromString("00000000-0000-0000-0000-000000000a04")

    @BeforeEach
    fun resetLimiter() {
        runtime.limiter.reset()
    }

    private fun tokenFor(id: UUID): String =
        Jwt
            .issuer("api-quarkus")
            .subject(id.toString())
            .groups(setOf("USER"))
            .sign()

    @Test
    fun `enforces read and write quotas per user, isolates accounts and omits X-RateLimit headers`() {
        val tokenA = tokenFor(userA)
        val tokenB = tokenFor(userB)

        given()
            .auth()
            .oauth2(tokenA)
            .get("/test-rate-limit/read")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(tokenA)
            .get("/test-rate-limit/read")
            .then()
            .statusCode(200)
        val response =
            given()
                .auth()
                .oauth2(tokenA)
                .get("/test-rate-limit/read")
                .then()
                .statusCode(429)
                .header("Retry-After", notNullValue())
                .header("Cache-Control", equalTo("private, no-store"))
                .header("Pragma", equalTo("no-cache"))
                .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
                .body("status", equalTo(429))
                .extract()
                .response()
        assertTrue(response.header("Retry-After").toLong() >= 1L)
        assertTrue(response.headers.none { it.name.startsWith("X-RateLimit", ignoreCase = true) })

        given()
            .auth()
            .oauth2(tokenB)
            .get("/test-rate-limit/read")
            .then()
            .statusCode(200)

        given()
            .auth()
            .oauth2(tokenA)
            .post("/test-rate-limit/write")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(tokenA)
            .post("/test-rate-limit/write")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
    }

    @Test
    fun `enforces global IP quotas for reads, writes, anonymous protected floods and 404 scans`() {
        // 3 distinct accounts consume the shared read:ip quota (6); 4th account on same IP hits 429.
        for (id in listOf(userA, userB, userC)) {
            val token = tokenFor(id)
            given()
                .auth()
                .oauth2(token)
                .get("/test-rate-limit/read")
                .then()
                .statusCode(200)
            given()
                .auth()
                .oauth2(token)
                .get("/test-rate-limit/read")
                .then()
                .statusCode(200)
        }
        given()
            .auth()
            .oauth2(tokenFor(userD))
            .get("/test-rate-limit/read")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        // Write IP quota (3) blocks 4th account even though it made 0 writes.
        for (id in listOf(userA, userB, userC)) {
            given()
                .auth()
                .oauth2(tokenFor(id))
                .post("/test-rate-limit/write")
                .then()
                .statusCode(200)
        }
        given()
            .auth()
            .oauth2(tokenFor(userD))
            .post("/test-rate-limit/write")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        // Anonymous flood against an @Authenticated route hits 429 after read:ip quota (6).
        runtime.limiter.reset()
        repeat(6) { given().get("/test-rate-limit/protected").then().statusCode(401) }
        given()
            .get("/test-rate-limit/protected")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        // 404 route scanning is also bounded by @PreMatching read:ip quota.
        runtime.limiter.reset()
        repeat(6) { given().get("/nonexistent-scan-$it").then().statusCode(404) }
        given()
            .get("/nonexistent-scan-final")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
    }

    @Test
    fun `excludes status GET and HEAD, health and OPTIONS preflight from rate limiting`() {
        repeat(10) {
            given().get("/status").then().statusCode(200)
            given().head("/status").then().statusCode(200)
            given().get("/q/health/live").then().statusCode(200)
            given().options("/test-rate-limit/read").then().statusCode(200)
        }
    }

    @Test
    fun `enforces class-level shared RateLimit, composition, strictness and fail-closed invalid`() {
        val tokenA = tokenFor(userA)
        val tokenB = tokenFor(userB)

        // Class-level @RateLimit(2, 60) is shared across /first and /second (2 total, not 2 each).
        given().get("/test-rate-limit-class/first").then().statusCode(200)
        given().get("/test-rate-limit-class/second").then().statusCode(200)
        given()
            .get("/test-rate-limit-class/second")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        // Tighter method-level @RateLimit(1, 60) blocks 2nd call to /tight while /first still fits class quota (2).
        runtime.limiter.reset()
        given().get("/test-rate-limit-class/tight").then().statusCode(200)
        given()
            .get("/test-rate-limit-class/tight")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
        given().get("/test-rate-limit-class/first").then().statusCode(200)

        // Method-level strict (1/min) vs relaxed (100/min cannot bypass global 2/min user quota).
        runtime.limiter.reset()
        given()
            .auth()
            .oauth2(tokenA)
            .get("/test-rate-limit/strict")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(tokenA)
            .get("/test-rate-limit/strict")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        given()
            .auth()
            .oauth2(tokenB)
            .get("/test-rate-limit/relaxed")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(tokenB)
            .get("/test-rate-limit/relaxed")
            .then()
            .statusCode(200)
        given()
            .auth()
            .oauth2(tokenB)
            .get("/test-rate-limit/relaxed")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))

        given()
            .get("/test-rate-limit/invalid")
            .then()
            .statusCode(500)
            .header("Cache-Control", equalTo("private, no-store"))
    }

    @Test
    fun `alternating anonymous and authenticated requests cannot bypass RateLimit IP cap`() {
        val tokenA = tokenFor(userA)
        given().get("/test-rate-limit/strict").then().statusCode(200)
        given()
            .auth()
            .oauth2(tokenA)
            .get("/test-rate-limit/strict")
            .then()
            .statusCode(429)
            .body("code", equalTo("RATE_LIMIT_EXCEEDED"))
    }
}
