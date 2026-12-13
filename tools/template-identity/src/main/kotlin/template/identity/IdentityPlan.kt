package template.identity

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal class Change(
    val source: String,
    val destination: String,
    val before: ByteArray,
    val after: ByteArray,
)

private class ProposedProject(
    private val contents: Map<String, ByteArray>,
) : ProjectView {
    override fun lines(relative: String) = contents[relative]?.decodeToString()?.lines().orEmpty()

    override fun sources(directory: String): List<String> {
        val prefix = "$directory/"
        return contents.keys.filter { it.startsWith(prefix) && it.endsWith(".kt") }
    }
}

internal class IdentityPlan(
    private val current: TemplateIdentity,
    private val target: TemplateIdentity,
) {
    private val directive = Regex("""\s*(package|import)\s+([\w.*]+).*""")
    private val settings = sites(current).zip(sites(target)).groupBy { it.first.path }

    fun prepare(
        files: ProjectFiles,
        targetPath: String,
    ): List<Change> {
        val changes = mutableListOf<Change>()
        val proposed = mutableMapOf<String, ByteArray>()
        val paths = mutableSetOf<String>()
        val packages =
            files.inputs.keys
                .filter { it.endsWith(".kt") }
                .map { it.substringAfter("/kotlin/").substringBeforeLast('/').replace('/', '.') }
                .toSet()
        for ((path, before) in files.inputs) {
            if (path.startsWith("template/")) continue
            val destination = destination(path)
            require(paths.add(destination.lowercase())) { "Duplicate project destination" }
            if (path != destination) {
                require(Files.notExists(files.resolve(destination), NOFOLLOW_LINKS)) { "Occupied Kotlin destination" }
            }
            val after = rewrite(path, before, packages)
            proposed[destination] = after
            if (path != destination || !before.contentEquals(after)) {
                changes += Change(path, destination, before, after)
            }
        }
        require(checkIdentity(ProposedProject(proposed), target, target).unchanged) { "Inconsistent proposed identity" }
        changes += Change(MANIFEST, MANIFEST, files.inputs.getValue(MANIFEST), files.inputs.getValue(targetPath))
        return changes
    }

    private fun sites(identity: TemplateIdentity) = managedSettings(identity) + kotlinReferences(identity)

    private fun destination(path: String): String {
        if (!path.endsWith(".kt")) return path
        val old = current.basePackage.replace('.', '/')
        val replacement = target.basePackage.replace('.', '/')
        return path.replaceFirst("/kotlin/$old/", "/kotlin/$replacement/")
    }

    private fun rewrite(
        path: String,
        before: ByteArray,
        packages: Set<String>,
    ): ByteArray {
        val replacements = settings[path].orEmpty()
        val kotlin = path.endsWith(".kt") && current.basePackage != target.basePackage
        var header = kotlin
        // Replace only matched ranges. Preserve the original line separators and final newline.
        var changedImport = false
        val updatedText =
            LINE.replace(before.decodeToString()) { match ->
                val line = match.value
                if (header && !HEADER.matches(line)) header = false
                val updated = if (header) rewriteDirective(line, packages) else line
                if (updated != line && line.startsWith("import ")) changedImport = true
                replacements.fold(updated) { result, (source, destination) -> source.rewrite(result, destination) }
            }
        return if (changedImport) orderImports(updatedText).encodeToByteArray() else updatedText.encodeToByteArray()
    }

    private fun rewriteDirective(
        line: String,
        packages: Set<String>,
    ): String {
        val match = directive.matchEntire(line) ?: return line
        val name = match.groupValues[2]
        val owner = if (match.groupValues[1] == "import") name.substringBeforeLast('.') else name
        // Third-party libraries can share a prefix with the source package.
        return if (owner in packages) {
            val range = requireNotNull(match.groups[2]).range
            line.replaceRange(range, target.basePackage + name.removePrefix(current.basePackage))
        } else {
            line
        }
    }

    // Follow the starter's ktlint layout only for an affected, uninterrupted import block.
    private fun orderImports(text: String): String {
        val imports =
            LINE
                .findAll(text)
                .takeWhile { HEADER.matches(it.value) }
                .filter { it.value.startsWith("import ") }
                .toList()
        if (imports.size < 2 || imports.any { !IMPORT.matches(it.value) }) return text
        val range = imports.first().range.first..imports.last().range.last
        val block = text.substring(range)
        return if (block.lines().size == imports.size) {
            val sorted = imports.map { it.value }.sortedWith(compareBy(::importGroup, { it })).iterator()
            text.replaceRange(range, LINE.replace(block) { sorted.next() })
        } else {
            text
        }
    }

    private fun importGroup(line: String): Int =
        when {
            " as " in line -> 2
            PLATFORM.containsMatchIn(line) -> 1
            else -> 0
        }

    private companion object {
        val PLATFORM = Regex("""^import (?:java|javax|kotlin)\.""")
        val IMPORT = Regex("""import [\w.*]+(?: as \w+)?""")
        val LINE = Regex("""[^\r\n]+""")
        val HEADER = Regex("""\s*(?:(?:package\s|import\s|//|/\*|\*|@file:).*)?""")
    }
}
