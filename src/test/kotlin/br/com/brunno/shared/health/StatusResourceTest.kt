package br.com.brunno.shared.health

import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val SERVICE = "inventory-example"
private const val TITLE = "Inventory API"
private const val API_VERSION = "3.2.1"

class ServiceIdentityProfile : QuarkusTestProfile {
    override fun getConfigOverrides() =
        mapOf(
            "quarkus.application.name" to SERVICE,
            "quarkus.smallrye-openapi.info-title" to TITLE,
            "quarkus.smallrye-openapi.info-version" to API_VERSION,
        )
}

@QuarkusTest
@TestProfile(ServiceIdentityProfile::class)
class StatusResourceTest {
    @Test
    fun `status exposes the configured application name and availability`() {
        val response =
            given()
                .get("/status")
                .then()
                .statusCode(200)
                .contentType(ContentType.JSON)
                .extract()
        assertEquals(mapOf("name" to SERVICE, "status" to "UP"), response.jsonPath().getMap<String, String>(""))
    }

    @Test
    fun `the generated API description uses its own title and version`() {
        val document =
            given()
                .accept(ContentType.JSON)
                .get("/q/openapi")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
        assertEquals(TITLE, document.getString("info.title"))
        assertEquals(API_VERSION, document.getString("info.version"))
        assertTrue("get" in document.getMap<String, Any>("paths.'/status'"))
    }
}
