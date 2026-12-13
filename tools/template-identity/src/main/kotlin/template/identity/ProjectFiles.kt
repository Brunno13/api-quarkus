package template.identity

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

internal const val MANIFEST = "template/identity.json"

internal interface ProjectView {
    fun lines(relative: String): List<String>

    fun sources(directory: String): List<String>
}

/** Keep the exact bytes validated by the checker for planning and conflict detection. */
internal class ProjectFiles(
    root: Path,
) : ProjectView {
    val root: Path = root.toRealPath()
    private val snapshots = linkedMapOf<String, ByteArray>()
    val inputs: Map<String, ByteArray> get() = snapshots

    fun manifest(relative: String): TemplateIdentity =
        IdentityManifest.parse(snapshots.getOrPut(relative) { IdentityManifest.readBytes(resolve(relative)) })

    override fun lines(relative: String): List<String> {
        val path = resolve(relative)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return emptyList()
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Missing managed file: $relative" }
        return snapshots
            .getOrPut(relative) { Files.readAllBytes(path) }
            .decodeToString(throwOnInvalidSequence = true)
            .lines()
    }

    override fun sources(directory: String): List<String> {
        val path = resolve(directory)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return emptyList()
        require(Files.isDirectory(path, NOFOLLOW_LINKS)) { "Missing Kotlin source tree: $directory" }
        return Files.walk(path).use { paths ->
            paths
                .map { entry ->
                    require(!Files.isSymbolicLink(entry)) { "Linked entry in $directory" }
                    entry
                }.filter { it.fileName.toString().endsWith(".kt") }
                .map { entry ->
                    val relative = root.relativize(entry).invariantSeparatorsPathString
                    require(relative.none(Char::isISOControl)) { "Invalid Kotlin source path" }
                    relative
                }.sorted()
                .toList()
        }
    }

    fun resolve(relative: String): Path {
        val path = root.resolve(relative).normalize()
        require(path.startsWith(root)) { "Path outside the template" }
        var cursor = root
        for (part in root.relativize(path)) {
            cursor = cursor.resolve(part)
            require(!Files.isSymbolicLink(cursor)) { "Linked project path" }
            if (cursor != path && !Files.notExists(cursor, NOFOLLOW_LINKS)) {
                require(Files.isDirectory(cursor, NOFOLLOW_LINKS) && cursor.toRealPath().startsWith(root)) {
                    "Invalid project directory"
                }
            }
        }
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            require(path.toRealPath().startsWith(root)) { "Resolved path outside the template" }
        }
        return path
    }
}
