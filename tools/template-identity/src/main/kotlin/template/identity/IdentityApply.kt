package template.identity

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

internal fun applyChanges(
    files: ProjectFiles,
    changes: List<Change>,
    afterWrite: (Change) -> Unit = {},
) {
    val journal = ChangeJournal(files)
    var complete = false
    try {
        changes.forEachIndexed(journal::stage)
        changes.forEachIndexed { index, change ->
            journal.install(index, change)
            afterWrite(change)
        }
        val result = ProjectFiles(files.root)
        val applied = result.manifest(MANIFEST)
        require(checkIdentity(result, applied, applied).unchanged) { "Final project verification failed" }
        complete = true
    } finally {
        journal.finish(complete)
    }
}

/** Stage the full batch first. Retain every original until the final verification succeeds. */
private class ChangeJournal(
    private val files: ProjectFiles,
) {
    private val directory = Files.createTempDirectory(files.root, ".identity-")
    private val undo = ArrayDeque<() -> Unit>()
    private val temporary = mutableListOf<Path>()

    fun stage(
        index: Int,
        change: Change,
    ) {
        val staged = directory.resolve("new-$index")
        temporary.add(staged)
        Files.copy(files.resolve(change.source), staged, NOFOLLOW_LINKS, COPY_ATTRIBUTES)
        require(staged.containsBytes(change.before)) { "Source changed during planning" }
        Files.write(staged, change.after, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
    }

    fun install(
        index: Int,
        change: Change,
    ) {
        val source = files.resolve(change.source)
        val destination = files.resolve(change.destination)
        createParent(destination.parent)
        val saved = directory.resolve("old-$index")
        Files.move(source, saved)
        undo.addFirst { Files.move(saved, source) }
        temporary.add(saved)
        require(saved.containsBytes(change.before)) { "Source changed during application" }
        // Never replace a destination that appeared after preflight.
        Files.move(directory.resolve("new-$index"), destination)
        undo.addFirst {
            require(destination.containsBytes(change.after)) { "Destination changed during application" }
            Files.delete(destination)
        }
    }

    private fun createParent(path: Path) {
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            createParent(path.parent)
            Files.createDirectory(path)
            undo.addFirst { Files.delete(path) }
        }
    }

    fun finish(complete: Boolean) {
        if (!complete) {
            val restored = undo.map { runCatching(it).isSuccess }
            require(restored.all { it }) { "Incomplete rollback. Inspect the retained .identity- directory." }
        }
        val cleaned = temporary.map { runCatching { Files.deleteIfExists(it) }.isSuccess }
        require(cleaned.all { it } && runCatching { Files.delete(directory) }.isSuccess) {
            "Project operation finished. Inspect the retained .identity- directory."
        }
    }
}

private fun Path.containsBytes(expected: ByteArray): Boolean =
    Files.isRegularFile(this, NOFOLLOW_LINKS) && Files.readAllBytes(this).contentEquals(expected)
