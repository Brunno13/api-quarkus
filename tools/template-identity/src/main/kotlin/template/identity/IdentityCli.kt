package template.identity

import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    exitProcess(runIdentity(Path.of("."), args.toList(), ::println))
}

private const val INVALID = 2
private const val TARGET_ARGUMENT_COUNT = 3
private const val USAGE = "Usage: --check [--target template/<name>.json] | --apply --target template/<name>.json"
private val publicManifest = Regex("template/[a-zA-Z0-9][a-zA-Z0-9_-]*[.]json")

internal fun runIdentity(
    root: Path,
    args: List<String>,
    report: (String) -> Unit,
): Int =
    try {
        val files = ProjectFiles(root)
        val current = files.manifest(MANIFEST)
        if (args == listOf("--validate")) {
            report("Template identity manifest is valid.")
            0
        } else {
            val path = targetPath(args)
            val target = path?.let(files::manifest) ?: current
            val check = checkIdentity(files, current, target)
            if (args.first() == "--apply" && check.consistent && !check.unchanged) {
                val plan = IdentityPlan(current, target).prepare(files, requireNotNull(path))
                applyChanges(files, plan)
                report("Applied project identity to ${plan.size} files.")
                0
            } else {
                check.reportTo(report)
            }
        }
    } catch (failure: IllegalArgumentException) {
        report("INVALID: ${failure.message}")
        INVALID
    } catch (_: IOException) {
        report("INVALID: Cannot access managed project files.")
        INVALID
    } catch (_: UncheckedIOException) {
        report("INVALID: Cannot enumerate Kotlin sources.")
        INVALID
    }

private fun targetPath(args: List<String>): String? {
    if (args == listOf("--check")) return null
    val supported = args.firstOrNull() in setOf("--check", "--apply")
    require(supported && args.size == TARGET_ARGUMENT_COUNT && args[1] == "--target") {
        USAGE
    }
    return args.last().replace('\\', '/').also { require(publicManifest.matches(it)) { USAGE } }
}
