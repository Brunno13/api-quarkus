package br.com.brunno.shared.health

import io.quarkus.test.junit.QuarkusIntegrationTest
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import io.restassured.path.json.JsonPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

@QuarkusIntegrationTest
class StatusResourceIT {
    @Test
    fun `status matches the packaged service identity`() {
        val service = JsonPath.from(File("template/identity.json")).getString("serviceName")
        assertFalse(service.isNullOrBlank())
        assertEquals(mapOf("name" to service, "status" to "UP"), getJson("/status").getMap<String, String>(""))
    }

    @ParameterizedTest
    @ValueSource(strings = ["/q/health", "/q/health/ready"])
    fun `health and readiness include a healthy MongoDB connection`(path: String) {
        val health = getJson(path)
        assertEquals("UP", health.getString("status"), path)
        val checks = health.getList<Map<String, Any>>("checks")
        assertTrue(checks.any { (it["name"] as? String)?.contains("mongo", ignoreCase = true) == true }, path)
        assertTrue(checks.all { it["status"] == "UP" }, path)
    }

    private fun getJson(path: String): JsonPath =
        given()
            .redirects()
            .follow(false)
            .get(path)
            .then()
            .statusCode(200)
            .contentType(ContentType.JSON)
            .extract()
            .jsonPath()
}
