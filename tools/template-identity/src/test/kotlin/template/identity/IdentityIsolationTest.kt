package template.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

class IdentityIsolationTest {
    @TempDir
    lateinit var root: Path
    private lateinit var fixture: CheckFixture
    private lateinit var requested: String

    @BeforeEach
    fun setup() {
        fixture = CheckFixture(root)
        fixture.create()
        requested = CheckFixture(root, "orders").manifest
        fixture.put(TARGET, requested)
    }

    @Test
    fun `private files and migrations are neither inputs nor outputs`() {
        val excluded = listOf(".env", "local.properties", "keys/example.pem", "db/migrations/V001__example.js")
        excluded.forEach { fixture.put(it, MARKER) }
        val files = ProjectFiles(root)
        val current = files.manifest(MANIFEST)
        val target = files.manifest(TARGET)
        assertTrue(checkIdentity(files, current, target).consistent)
        assertTrue(excluded.none { it in files.inputs })
        val plan = IdentityPlan(current, target).prepare(files, TARGET)
        assertTrue(plan.none { it.source in excluded || it.destination in excluded })
        val before = excluded.associateWith { Files.getLastModifiedTime(root.resolve(it)) }
        execute("--check", 1)
        execute("--apply", 0)
        execute("--check", 0)
        assertEquals(before, excluded.associateWith { Files.getLastModifiedTime(root.resolve(it)) })
        val marked =
            Files.walk(root).use { paths ->
                paths
                    .filter { Files.isRegularFile(it) && MARKER in Files.readString(it) }
                    .map { root.relativize(it).invariantSeparatorsPathString }
                    .toList()
            }
        assertEquals(excluded.toSet(), marked.toSet())
    }

    @Test
    fun `only current fingerprints follow a moved package even when the original paths coincide`() {
        val ignore = ".gitleaksignore"
        val original = Files.readAllLines(root.resolve(ignore)).filter { it.startsWith("src/") }
        val history = original.map { "a".repeat(40) + ":" + it }
        fixture.put(ignore, (original + history).joinToString("\n"))
        execute("--apply", 0)
        val moved = original.map { it.replace("sample/catalog/", "sample/orders/") }
        assertEquals(moved + history, Files.readAllLines(root.resolve(ignore)))
    }

    @Test
    fun `database guard stays intact while the public database default changes`() {
        val suffix = "support/MongoIntegrationTestProfile.kt"
        val guard = "require(database.startsWith(\"api_quarkus_it_\"))"
        fixture.put("src/test/kotlin/org/sample/catalog/$suffix", "package org.sample.catalog.support\n$guard")
        execute("--apply", 0)
        val moved = Files.readAllLines(root.resolve("src/test/kotlin/org/sample/orders/$suffix"))
        assertEquals(listOf("package org.sample.orders.support", guard), moved)
        val settings = Files.readString(root.resolve("src/main/resources/application.properties"))
        assertTrue("MONGODB_DATABASE:orders_data" in settings)
    }

    @ParameterizedTest
    @ValueSource(strings = ["api_quarkus_it_example", "api_quarkus_it_", "privateMarker/invalid", "privateMarker\n"])
    fun `unsafe database names leave every file unchanged`(name: String) {
        fixture.put(TARGET, requested.replace("orders_data", name))
        val before = snapshot()
        execute("--check", 2)
        execute("--apply", 2)
        assertEquals(before, snapshot())
    }

    @Test
    fun `unknown credential fields never reach diagnostics or the applied manifest`() {
        fixture.put(TARGET, requested.replaceFirst("{", "{\"credential\":\"$MARKER\","))
        val before = snapshot()
        execute("--check", 2)
        execute("--apply", 2)
        assertEquals(before, snapshot())
    }

    private fun execute(
        command: String,
        expected: Int,
    ) {
        val output = mutableListOf<String>()
        val result = runIdentity(root, listOf(command, "--target", TARGET), output::add)
        assertFalse(output.any { MARKER in it })
        assertEquals(expected, result)
    }

    private fun snapshot() =
        Files.walk(root).use { paths ->
            paths.filter { Files.isRegularFile(it) }.toList().associateWith {
                Files.readString(it) to Files.getLastModifiedTime(it)
            }
        }

    private companion object {
        const val TARGET = "template/orders.json"
        const val MARKER = "privateMarker"
    }
}
