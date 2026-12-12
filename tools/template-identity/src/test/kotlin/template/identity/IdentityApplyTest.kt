package template.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.invariantSeparatorsPathString

class IdentityApplyTest {
    @TempDir
    lateinit var root: Path
    private lateinit var fixture: CheckFixture
    private lateinit var target: String
    private val apply = listOf("--apply", "--target", TARGET)

    @BeforeEach
    fun setup() {
        fixture = CheckFixture(root)
        fixture.create()
        target = CheckFixture(root, "orders").manifest
        fixture.put(TARGET, target)
        fixture.put(".env", "privateMarker")
        fixture.put("local.properties", "privateMarker")
    }

    @Test
    fun `apply matches an independent fork and the second run writes nothing`(
        @TempDir fork: Path,
    ) {
        CheckFixture(fork, "orders").create()
        val before = snapshot()
        assertTrue(run(0).single().startsWith("Applied"))
        Files.walk(fork).use { paths ->
            paths.filter { Files.isRegularFile(it) }.forEach {
                assertEquals(Files.readString(it), Files.readString(root.resolve(fork.relativize(it))))
            }
        }
        assertFalse(Files.exists(root.resolve(NATIVE)))
        val applied = snapshot()
        for (file in listOf(".env", "local.properties", TARGET)) assertEquals(before[file], applied[file])
        run(0, listOf("--check"))
        run(0, listOf("--check", "--target", TARGET))
        assertEquals("Project identity matches the manifest.", run(0).single())
        assertEquals(applied, snapshot())
    }

    @Test
    fun `preserve line endings and unrelated edits`() {
        val notes = "\r\n// catalog-api\r\nval label = \"catalog-api\""
        fixture.put("settings.gradle.kts", "rootProject.name = \"catalog-api\"$notes")
        val extra = "\nimport org.sample.catalogue.Other\nclass Other { val label = \"org.sample.catalog\" }"
        fixture.put(NATIVE, Files.readString(root.resolve(NATIVE)) + extra)
        run(0)
        assertEquals("rootProject.name = \"orders-api\"$notes", Files.readString(root.resolve("settings.gradle.kts")))
        val result = Files.readString(root.resolve(NATIVE.replace("catalog", "orders")))
        assertTrue("import org.sample.catalogue.Other" in result.lines())
        assertTrue(result.endsWith(extra.substringAfterLast('\n')))
    }

    @Test
    fun `an external library sharing the package prefix keeps its original import`() {
        val library = "import org.sample.catalog.external.Library"
        fixture.put(NATIVE, Files.readString(root.resolve(NATIVE)) + "\n$library")
        run(0)
        assertTrue(library in Files.readAllLines(root.resolve(NATIVE.replace("catalog", "orders"))))
    }

    @Test
    fun `moved imports follow the platform and alias order without changing CRLF or the body`() {
        val old = "import org.sample.catalog.shared.health.StatusResource"
        val next = old.replace("catalog", "orders")
        val external = "import org.sample.example.External"
        val platform = listOf("import java.util.UUID", "import kotlin.time.Duration", "import a.Helper as H")
        val body = listOf("", "class Smoke", "// $old")
        val source = listOf("package org.sample.catalog", "", old, external) + platform + body
        val expected = listOf("package org.sample.orders", "", external, next) + platform + body
        fixture.put(NATIVE, source.joinToString("\r\n"))
        run(0)
        val moved = root.resolve(NATIVE.replace("catalog", "orders"))
        assertEquals(expected.joinToString("\r\n"), Files.readString(moved))
    }

    @Test
    fun `versions change independently without rewriting sources`() {
        val updated = fixture.manifest.replace("2.0.0-SNAPSHOT", "2.1.0")
        fixture.put(TARGET, updated)
        val before = snapshot()
        run(0)
        assertEquals(setOf(MANIFEST, "build.gradle.kts"), snapshot().filter { before[it.key] != it.value }.keys)
        fixture.put(TARGET, updated.replace("1.1.0", "1.1.1"))
        val next = snapshot()
        run(0)
        assertEquals(setOf(MANIFEST, PROPERTIES), snapshot().filter { next[it.key] != it.value }.keys)
        run(0, listOf("--check"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["org.class", "org.con", "org/invalid", "org..sample", "../outside"])
    fun `invalid package fails before writing`(value: String) {
        fixture.put(TARGET, target.replace("org.sample.orders", value))
        reject(2)
    }

    @Test
    fun `unsafe or inconsistent target fails before writing`() {
        fixture.put(TARGET, target.replace("orders-api", "Invalid Service"))
        reject(2)
        fixture.put(TARGET, target.replaceFirst("{", "{\"privateMarker\":\"privateMarker\","))
        reject(2)
        reject(2, apply.dropLast(1) + "template/../privateMarker.json")
        fixture.put(TARGET, target.replace("orders-api", "unexpected-issuer"))
        reject(2)
    }

    @Test
    fun `source drift blocks application`() {
        fixture.put("settings.gradle.kts", "rootProject.name = \"privateMarker\"")
        reject(1)
    }

    @Test
    fun `occupied destination stays intact`() {
        fixture.put(NATIVE.replace("catalog", "orders"), "privateMarker")
        reject(1)
    }

    @Test
    fun `a file blocking a directory fails preflight`() {
        fixture.put("src/native-test/kotlin/org/sample/orders", "privateMarker")
        reject(2)
    }

    @ParameterizedTest
    @ValueSource(strings = [NATIVE, MANIFEST])
    fun `restore paths contents and timestamps after a write failure`(failurePoint: String) {
        val before = snapshot()
        val (files, plan) = plan()
        assertEquals(MANIFEST, plan.last().source)
        val error =
            assertThrows(IOException::class.java) {
                applyChanges(files, plan) {
                    if (it.source == failurePoint) throw IOException("injected")
                }
            }
        assertEquals("injected", error.message)
        assertEquals(before, snapshot())
        run(0, listOf("--check"))
    }

    @Test
    fun `keep edits made after preflight`() {
        val (files, plan) = plan()
        fixture.put(NATIVE, "privateMarker")
        val before = snapshot()
        assertThrows(IllegalArgumentException::class.java) { applyChanges(files, plan) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `final verification rolls back while retaining an unrelated addition`() {
        val before = snapshot()
        val (files, plan) = plan()
        val extra = NATIVE.replace("Smoke.kt", "Extra.kt")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                applyChanges(files, plan) {
                    if (it.source == MANIFEST) fixture.put(extra, "privateMarker")
                }
            }
        assertEquals("Final project verification failed", error.message)
        assertEquals("privateMarker", Files.readString(root.resolve(extra)))
        assertEquals(before, snapshot() - extra)
    }

    private fun plan(): Pair<ProjectFiles, List<Change>> {
        val files = ProjectFiles(root)
        val current = files.manifest(MANIFEST)
        val requested = files.manifest(TARGET)
        assertTrue(checkIdentity(files, current, requested).consistent)
        return files to IdentityPlan(current, requested).prepare(files, TARGET)
    }

    private fun reject(
        code: Int,
        args: List<String> = apply,
    ) {
        val before = snapshot()
        run(code, args)
        assertEquals(before, snapshot())
    }

    private fun run(
        code: Int,
        args: List<String> = apply,
    ): List<String> {
        val output = mutableListOf<String>()
        val actual = runIdentity(root, args, output::add)
        assertFalse(output.any { it.contains("privateMarker") })
        assertEquals(code, actual, output.joinToString("\n"))
        return output
    }

    private fun snapshot(): Map<String, Pair<String, FileTime>?> =
        Files.walk(root).use { paths ->
            paths.toList().associate {
                root.relativize(it).invariantSeparatorsPathString to
                    if (Files.isDirectory(it)) null else Files.readString(it) to Files.getLastModifiedTime(it)
            }
        }

    private companion object {
        const val TARGET = "template/target.json"
        const val PROPERTIES = "src/main/resources/application.properties"
        const val NATIVE = "src/native-test/kotlin/org/sample/catalog/Smoke.kt"
    }
}
