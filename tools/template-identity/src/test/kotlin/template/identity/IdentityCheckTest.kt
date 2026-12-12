package template.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

class IdentityCheckTest {
    @TempDir
    lateinit var root: Path
    private lateinit var fixture: CheckFixture
    private val preview = listOf("--check", "--target", "template/target.json")

    @BeforeEach
    fun setup() {
        fixture = CheckFixture(root)
        fixture.create()
        fixture.put(".env", "privateMarker")
        fixture.put("local.properties", "privateMarker")
        fixture.put("template/target.json", CheckFixture(root, "orders").manifest)
    }

    @Test
    fun `clean source and equivalent identity pass repeatedly`() {
        fixture.put("template/target.json", fixture.manifest)
        val output = verify(0)
        assertEquals(output, verify(0, preview))
        assertEquals(output, verify(0))
    }

    @Test
    fun `preview lists changes in stable order without editing either manifest`() {
        val output = verify(1, preview)
        assertEquals(output.sorted().distinct(), output)
        assertEquals(output, verify(1, preview))
        assertTrue(output.contains("UPDATE serviceName src/main/resources/application.properties"))
        assertTrue(output.contains("UPDATE imageName src/main/docker/Dockerfile.jvm"))
        assertTrue(output.contains("UPDATE basePackage .gitleaksignore"))
        assertTrue(output.contains("MOVE basePackage src/native-test/kotlin/org/sample/catalog/Smoke.kt"))
        assertTrue(output.none { it.contains("projectVersion") || it.contains("openApiVersion") })
        assertTrue(output.none { it.contains("orders") })
    }

    @Test
    fun `an already personalized project passes even with historical fingerprints`() {
        val fork = root.resolve("fork")
        CheckFixture(fork, "orders").create()
        val before = snapshot()
        assertEquals(0, runIdentity(fork, listOf("--check")) {})
        assertEquals(before, snapshot())
    }

    @ParameterizedTest
    @CsvSource(
        "serviceName,settings.gradle.kts,catalog-api",
        "serviceName,src/main/resources/application.properties,JWT_ISSUER:catalog-api",
        "serviceName,.env.example,catalog-api-backend",
        "gradleGroup,build.gradle.kts,org.catalog",
        "projectVersion,build.gradle.kts,2.0.0-SNAPSHOT",
        "openApiTitle,src/main/resources/application.properties,catalog API",
        "openApiVersion,src/main/resources/application.properties,1.1.0",
        "databaseName,src/main/resources/application.properties,catalog_data",
        "%prod.mp.jwt.verify.issuer,src/main/resources/application.properties,JWT_ISSUER}",
        "%prod.mp.jwt.verify.audiences,src/main/resources/application.properties,JWT_AUDIENCE}",
        "imageName,src/main/docker/Dockerfile.native,catalog-server",
        "imageName,README.md,catalog-server",
        "basePackage,.gitleaksignore,org/sample/catalog",
        "basePackage,scripts/ci/aqk15_gitleaks_gate.py,org/sample/catalog",
        "basePackage,src/test/kotlin/org/sample/catalog/architecture/ArchitectureRulesTest.kt,org.sample.catalog",
        "serviceName,src/main/kotlin/org/sample/catalog/shared/health/StatusResource.kt,quarkus.application.name",
        "serviceName,src/main/kotlin/org/sample/catalog/shared/health/StatusResource.kt,name = applicationName",
    )
    fun `report source drift instead of a target preview`(
        field: String,
        path: String,
        oldValue: String,
    ) {
        val text = Files.readString(root.resolve(path))
        fixture.put(path, text.replaceFirst(oldValue, "privateMarker"))
        val result = verify(1, preview)
        assertTrue("DRIFT $field $path" in result)
        assertTrue(result.all { it.startsWith("DRIFT ") })
    }

    @Test
    fun `duplicate settings missing files stale imports and misplaced declarations are all reported`() {
        fixture.put("settings.gradle.kts", "rootProject.name = \"catalog-api\"\n".repeat(2))
        Files.delete(root.resolve(".env.example"))
        val native = "src/native-test/kotlin/org/sample/catalog/Smoke.kt"
        fixture.put(native, "package org.sample.catalog\nimport org.old.shared.health.StatusResource")
        val moved = "src/main/kotlin/org/sample/catalog/other/Example.kt"
        fixture.put(moved, "package org.sample.catalog")
        val result = verify(1)
        assertTrue("DRIFT serviceName settings.gradle.kts" in result)
        assertTrue("DRIFT databaseName .env.example" in result)
        assertTrue("DRIFT basePackage $native" in result)
        assertTrue("DRIFT basePackage $moved" in result)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [".env", "template/../hidden.json", "../target.json", "/privateMarker.json", "template/.env"],
    )
    fun `only named public manifests are accepted`(path: String) {
        assertTrue(verify(2, preview.dropLast(1) + path).single().startsWith("INVALID:"))
    }

    @Test
    fun `invalid inputs and unsupported commands are distinct from drift`() {
        fixture.put("template/target.json", "{ privateMarker")
        verify(2, preview)
        verify(2, listOf("--apply"))
        verify(2, listOf("--check", "--target"))
        fixture.put(MANIFEST, "{}")
        verify(2)
    }

    private fun verify(
        expected: Int,
        args: List<String> = listOf("--check"),
    ): List<String> {
        val before = snapshot()
        val output = mutableListOf<String>()
        val status = runIdentity(root, args, output::add)
        assertEquals(before, snapshot())
        assertFalse(output.any { it.contains("privateMarker") })
        assertEquals(expected, status, output.joinToString("\n"))
        return output
    }

    private fun snapshot(): Map<String, Pair<Int, Long>> =
        Files.walk(root).use { paths ->
            paths.filter { Files.isRegularFile(it) }.toList().associate {
                root.relativize(it).invariantSeparatorsPathString to
                    (Files.readAllBytes(it).contentHashCode() to Files.getLastModifiedTime(it).toMillis())
            }
        }
}
