package template.identity

import kotlin.reflect.KProperty1

internal typealias Field = KProperty1<TemplateIdentity, String>

internal class IdentityCheck(
    val current: TemplateIdentity,
    private val target: TemplateIdentity,
) {
    private val differences = sortedSetOf<String>()
    private val changes = sortedSetOf<String>()
    val consistent: Boolean get() = differences.isEmpty()
    val unchanged: Boolean get() = consistent && changes.isEmpty()

    fun invariant(
        path: String,
        field: String,
        consistent: Boolean,
    ) {
        if (!consistent) differences += "DRIFT $field $path"
    }

    fun inspect(
        path: String,
        field: Field,
        consistent: Boolean,
        action: String = "UPDATE",
    ) {
        invariant(path, field.name, consistent)
        if (consistent && field.get(current) != field.get(target)) {
            changes += "$action ${field.name} $path"
            changes += "UPDATE ${field.name} $MANIFEST"
        }
    }

    fun reportTo(report: (String) -> Unit): Int {
        // Never propose a transformation from an ambiguous source identity.
        val output = differences.ifEmpty { changes }
        output.forEach(report)
        if (output.isEmpty()) {
            report("Project identity matches the manifest.")
            return 0
        }
        return 1
    }
}

internal fun checkIdentity(
    files: ProjectView,
    current: TemplateIdentity,
    target: TemplateIdentity,
): IdentityCheck {
    val check = IdentityCheck(current, target)
    managedSettings(current).groupBy { it.path }.forEach { (path, settings) ->
        val lines = files.lines(path)
        settings.forEach { check.inspect(path, it.field, it.matches(lines)) }
    }
    check.inspectProductionIssuer(files)
    check.inspectSources(files)
    return check
}
