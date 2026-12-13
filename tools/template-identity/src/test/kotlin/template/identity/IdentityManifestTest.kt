package template.identity

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path

class IdentityManifestTest {
    @TempDir
    lateinit var directory: Path

    private val valid =
        """
        {
          "serviceName": "catalog-api",
          "gradleGroup": "org.example",
          "projectVersion": "2.0.0-SNAPSHOT",
          "basePackage": "org.example.catalog",
          "openApiTitle": "Catálogo API",
          "openApiVersion": "1.2.3",
          "imageName": "catalog-server",
          "databaseName": "catalog_api"
        }
        """.trimIndent()

    @Test
    fun `reads independent coordinates from UTF-8 without modifying the file`() {
        val file = write(valid)
        val identity = IdentityManifest.read(file)
        assertEquals("catalog-api", identity.serviceName)
        assertEquals("org.example", identity.gradleGroup)
        assertEquals("2.0.0-SNAPSHOT", identity.projectVersion)
        assertEquals("org.example.catalog", identity.basePackage)
        assertEquals("Catálogo API", identity.openApiTitle)
        assertEquals("1.2.3", identity.openApiVersion)
        assertEquals("catalog-server", identity.imageName)
        assertEquals("catalog_api", identity.databaseName)
        assertArrayEquals(valid.encodeToByteArray(), Files.readAllBytes(file))
    }

    @Test
    fun `each field is mandatory and accepts only a JSON string`() {
        val entries =
            valid
                .lines()
                .drop(1)
                .dropLast(1)
                .map { it.removeSuffix(",") }
        for (entry in entries) {
            reject((entries - entry).joinToString(",", "{", "}"))
            for (invalid in listOf("true", "1", "null", "[]", "{}", "\"\"")) {
                reject(valid.replace(entry, entry.substringBefore(':') + ": " + invalid))
            }
        }
    }

    @Test
    fun `rejects additional and duplicate keys without echoing them`() {
        for (key in listOf("privateMarker", "serviceName")) {
            reject(valid.replaceFirst("{", """{"$key":"privateMarker","""))
        }
    }

    @Test
    fun `rejects malformed or trailing JSON without exposing parser input`() {
        listOf("", "[]", "{}", "null", "privateMarker", valid.dropLast(1), "$valid {}", "$valid privateMarker")
            .forEach { reject(it) }
    }

    @Test
    fun `rejects missing files directories invalid UTF-8 and oversized documents`() {
        assertThrows(IllegalArgumentException::class.java) { IdentityManifest.read(directory.resolve("missing")) }
        assertThrows(IllegalArgumentException::class.java) { IdentityManifest.read(directory) }
        val file = Files.write(directory.resolve("invalid.json"), byteArrayOf(0xC3.toByte(), 0x28))
        assertThrows(IllegalArgumentException::class.java) { IdentityManifest.read(file) }
        reject(valid + " ".repeat(16 * 1024))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "org..example", "org.1example", ".example", "org.example.", "org.example-name",
            "org.class.api", "org.when", "org.con", "org.lpt1", "java.app", "kotlin.app", "../other",
        ],
    )
    fun `rejects invalid source packages`(name: String) {
        reject(valid.replace("org.example.catalog", name))
    }

    @Test
    fun `rejects unsafe or inconsistent field formats`() {
        val invalid =
            mapOf(
                "catalog-api" to "bad--name",
                "\"org.example\"" to "\"org..example\"",
                "2.0.0-SNAPSHOT" to "latest",
                "Catálogo API" to "privateMarker\\nadditional.property=true",
                "1.2.3" to "1.0",
                "catalog-server" to "other/service",
                "catalog_api" to "api_quarkus_it_guard",
            )
        invalid.forEach { (original, replacement) -> reject(valid.replace(original, replacement)) }
        reject(valid.replace("catalog_api", "x".repeat(64)))
        reject(valid.replace("catalog-api", "x".repeat(129)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["admin", "local", "config"])
    fun `rejects MongoDB reserved database names`(name: String) {
        reject(valid.replace("catalog_api", name))
    }

    @Test
    fun `accepts boundary lengths and a dotted version qualifier`() {
        val content =
            valid
                .replace("catalog-api", "a".repeat(128))
                .replace("catalog_api", "b".repeat(63))
                .replace("1.2.3", "1.2.3-rc.1")
        val identity = IdentityManifest.read(write(content))
        assertEquals(128, identity.serviceName.length)
        assertEquals(63, identity.databaseName.length)
        assertEquals("1.2.3-rc.1", identity.openApiVersion)
    }

    private fun write(content: String): Path = Files.writeString(directory.resolve("identity.json"), content)

    private fun reject(content: String) {
        val file = write(content)
        val error = assertThrows(IllegalArgumentException::class.java) { IdentityManifest.read(file) }
        assertFalse(error.stackTraceToString().contains("privateMarker"))
        assertNull(error.cause)
        assertEquals(content, Files.readString(file))
    }
}
