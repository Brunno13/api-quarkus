package br.com.brunno.shared.http

import io.quarkus.arc.profile.IfBuildProfile
import io.quarkus.test.common.http.TestHTTPResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.vertx.core.http.HttpServerRequest
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.core.Context
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.URI

private const val CLIENT = "192.0.2.15"
private const val WEB_ORIGIN = "https://app.example.test"
private const val PEER_PATH = "/test/http-peer"

// Test-only probe for the same Vert.x address used by production login admission.
@Path(PEER_PATH)
@IfBuildProfile("test")
class PeerProbe {
    @GET
    fun peer(
        @Context request: HttpServerRequest,
    ): String = request.remoteAddress().hostAddress()
}

private fun peerWithHeaders(): String =
    given()
        .header("Forwarded", "for=192.0.2.99")
        .header("X-Forwarded-For", CLIENT)
        .get(PEER_PATH)
        .then()
        .statusCode(200)
        .extract()
        .asString()

@QuarkusTest
class DirectHttpBoundaryTest {
    @TestHTTPResource
    lateinit var baseUri: URI

    @Test
    fun `direct connections ignore both forwarding families`() {
        assertTrue(InetAddress.getByName(peerWithHeaders()).isLoopbackAddress)
    }

    @Test
    fun `same origin and native requests work while other origins are blocked by default`() {
        given().get("/status").then().statusCode(200)
        given()
            .header("Origin", baseUri.toString().trimEnd('/'))
            .get("/status")
            .then()
            .statusCode(200)
        val denied = given().header("Origin", WEB_ORIGIN).get("/status")
        assertEquals(403, denied.statusCode)
        assertNull(denied.header("Access-Control-Allow-Origin"))
    }
}

class UntrustedPeerProfile : QuarkusTestProfile {
    override fun getConfigOverrides() =
        mapOf(
            "quarkus.http.proxy.proxy-address-forwarding" to "true",
            "quarkus.http.proxy.trusted-proxies" to "192.0.2.0/24",
        )
}

@QuarkusTest
@TestProfile(UntrustedPeerProfile::class)
class UntrustedHttpBoundaryTest {
    @Test
    fun `forwarding ignores a peer outside the configured network`() {
        assertTrue(InetAddress.getByName(peerWithHeaders()).isLoopbackAddress)
    }
}

class TrustedPeerProfile : QuarkusTestProfile {
    override fun getConfigOverrides() =
        mapOf(
            "quarkus.http.proxy.proxy-address-forwarding" to "true",
            "quarkus.http.proxy.trusted-proxies" to "127.0.0.1,::1",
            "quarkus.http.cors.origins" to "$WEB_ORIGIN,http://localhost:5173",
        )
}

@QuarkusTest
@TestProfile(TrustedPeerProfile::class)
class TrustedHttpBoundaryTest {
    @Test
    fun `only X-Forwarded-For affects client IP for a trusted peer`() {
        assertEquals(CLIENT, peerWithHeaders())
        val address = given().header("Forwarded", "for=$CLIENT").get(PEER_PATH).asString()
        assertTrue(InetAddress.getByName(address).isLoopbackAddress)
    }

    @Test
    fun `exact origins can read retry information without credentialed CORS`() {
        for (origin in listOf(WEB_ORIGIN, "http://localhost:5173")) {
            val response = given().header("Origin", origin).get("/status")
            assertEquals(200, response.statusCode)
            assertEquals(origin, response.header("Access-Control-Allow-Origin"))
            assertEquals("Retry-After,Content-Language", response.header("Access-Control-Expose-Headers"))
            assertFalse(response.header("Access-Control-Allow-Credentials").equals("true", ignoreCase = true))
        }
    }

    @Test
    fun `similar origins and opaque origins are refused before login`() {
        for (origin in listOf("null", "$WEB_ORIGIN.evil.test", "$WEB_ORIGIN:8443", "http://app.example.test")) {
            val response = given().header("Origin", origin).post("/auth/login")
            assertEquals(403, response.statusCode)
            assertNull(response.header("Access-Control-Allow-Origin"))
        }
    }

    @Test
    fun `preflight from an unlisted origin is refused`() {
        val response =
            given()
                .header("Origin", "https://unlisted.example.test")
                .header("Access-Control-Request-Method", "POST")
                .options("/auth/login")
        assertEquals(403, response.statusCode)
        assertNull(response.header("Access-Control-Allow-Origin"))
    }

    @Test
    fun `preflight grants only the API methods and bearer request headers`() {
        val response =
            given()
                .header("Origin", WEB_ORIGIN)
                .header("Access-Control-Request-Method", "PUT")
                .header("Access-Control-Request-Headers", "Authorization,Content-Type,Accept-Language")
                .options("/users/00000000-0000-0000-0000-000000000001/credentials")
        assertEquals(200, response.statusCode)
        assertEquals(WEB_ORIGIN, response.header("Access-Control-Allow-Origin"))
        assertEquals(setOf("GET", "POST", "PUT", "DELETE"), response.headerValues("Methods"))
        assertEquals(setOf("Authorization", "Content-Type", "Accept-Language"), response.headerValues("Headers"))
    }

    @Test
    fun `only approved browser origins can preflight avatar removal`() {
        fun preflight(origin: String) =
            given()
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "DELETE")
                .header("Access-Control-Request-Headers", "Authorization")
                .options("/profile/me/avatar")
        assertEquals(200, preflight(WEB_ORIGIN).statusCode)
        assertEquals(403, preflight("https://unlisted.example.test").statusCode)
    }

    private fun io.restassured.response.Response.headerValues(suffix: String) =
        header("Access-Control-Allow-$suffix").split(',').map { it.trim() }.toSet()
}
