package template.identity

/** Only public values that can be written to the managed project files. */
class TemplateIdentity internal constructor(
    fields: Map<String, String>,
) {
    val serviceName = fields.required("serviceName", SLUG)
    val gradleGroup = fields.required("gradleGroup", GROUP)
    val projectVersion = fields.required("projectVersion", VERSION)
    val basePackage = fields.required("basePackage", PACKAGE)
    val openApiTitle = fields.required("openApiTitle", TITLE)
    val openApiVersion = fields.required("openApiVersion", VERSION)
    val imageName = fields.required("imageName", SLUG)
    val databaseName = fields.required("databaseName", DATABASE)

    init {
        // All required fields have been read and duplicate JSON keys are rejected by the reader.
        require(fields.size == FIELD_COUNT) { "Unexpected identity field" }
        require(basePackage.split('.').none { it in RESERVED_WORDS || DEVICE.matches(it) }) {
            "Reserved basePackage segment"
        }
        require(basePackage.substringBefore('.') !in setOf("kotlin", "java")) { "Reserved basePackage root" }
        require(databaseName !in setOf("admin", "local", "config")) { "Reserved databaseName" }
        require(!databaseName.startsWith("api_quarkus_it_")) { "Integration database prefix is reserved" }
    }

    private companion object {
        const val FIELD_COUNT = 8
        const val MAX_FIELD_LENGTH = 128
        val SLUG = Regex("[a-z][a-z0-9]*(?:-[a-z0-9]+)*")
        val GROUP = Regex("[a-z][a-z0-9_]*(?:[.-][a-z][a-z0-9_]*)*")
        val PACKAGE = Regex("[a-z][a-z0-9_]*(?:[.][a-z][a-z0-9_]*)*")
        val VERSION = Regex("[0-9]+[.][0-9]+[.][0-9]+(?:-[a-zA-Z0-9]+(?:[.-][a-zA-Z0-9]+)*)?")
        val TITLE = Regex("""[\p{L}\p{N}][\p{L}\p{N} ._()-]*""")
        val DATABASE = Regex("[a-z][a-z0-9_]{0,62}")
        val DEVICE = Regex("con|prn|aux|nul|com[1-9]|lpt[1-9]")
        val RESERVED_WORDS =
            setOf(
                "as",
                "break",
                "class",
                "continue",
                "do",
                "else",
                "false",
                "for",
                "fun",
                "if",
                "in",
                "interface",
                "is",
                "null",
                "object",
                "package",
                "return",
                "super",
                "this",
                "throw",
                "true",
                "try",
                "typealias",
                "typeof",
                "val",
                "var",
                "when",
                "while",
            )

        fun Map<String, String>.required(
            field: String,
            pattern: Regex,
        ): String {
            val value = requireNotNull(this[field]) { "Missing identity field: $field" }
            require(value.length <= MAX_FIELD_LENGTH && value == value.trim() && pattern.matches(value)) {
                "Invalid identity field: $field"
            }
            return value
        }
    }
}
