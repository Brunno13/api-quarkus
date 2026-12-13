package template.identity

private const val PROPERTIES = "src/main/resources/application.properties"
private const val ENV = ".env.example"
private const val README = "README.md"
private const val JVM_IMAGE_EXAMPLES = 3

/** Match the whole setting, including its key. Missing or ambiguous anchors must fail the check. */
internal class ManagedSetting(
    val path: String,
    val field: Field,
    private val pattern: Regex,
    private val expected: String,
    private val occurrences: Int = 1,
) {
    fun rewrite(
        line: String,
        target: ManagedSetting,
    ): String {
        val value = pattern.matchEntire(line)?.groups?.get(1) ?: return line
        require(value.value == expected && target.field == field) { "Ambiguous setting in $path" }
        return line.replaceRange(value.range, target.expected)
    }

    fun matches(lines: List<String>): Boolean {
        val matches = lines.mapNotNull(pattern::matchEntire)
        return matches.size == occurrences && matches.all { it.groupValues[1] == expected }
    }
}

internal fun managedSettings(identity: TemplateIdentity): List<ManagedSetting> =
    gradleSettings(identity) + runtimeSettings(identity) + imageReferences(identity) + packageReferences(identity)

internal fun IdentityCheck.inspectProductionIssuer(files: ProjectView) {
    val lines = files.lines(PROPERTIES)
    for ((key, variable) in listOf("issuer" to "JWT_ISSUER", "audiences" to "JWT_AUDIENCE")) {
        val property = "%prod.mp.jwt.verify.$key"
        val values = lines.mapNotNull(Regex("""\s*${Regex.escape(property)}\s*[:=](.*)""")::matchEntire)
        invariant(PROPERTIES, property, values.singleOrNull()?.groupValues?.get(1) == "\${$variable}")
    }
}

private fun gradleSettings(identity: TemplateIdentity): List<ManagedSetting> {
    fun assignment(
        path: String,
        key: String,
        field: Field,
    ) = ManagedSetting(path, field, Regex("""${Regex.escape(key)}\s*=\s*(.*)"""), "\"${field.get(identity)}\"")
    return listOf(
        assignment("settings.gradle.kts", "rootProject.name", TemplateIdentity::serviceName),
        assignment("build.gradle.kts", "group", TemplateIdentity::gradleGroup),
        assignment("build.gradle.kts", "version", TemplateIdentity::projectVersion),
    )
}

private fun runtimeSettings(identity: TemplateIdentity): List<ManagedSetting> {
    fun setting(
        path: String,
        key: String,
        field: Field,
        value: String = field.get(identity),
    ) = ManagedSetting(path, field, Regex("""\s*${Regex.escape(key)}\s*[:=](.*)"""), value)

    val service = TemplateIdentity::serviceName
    val database = TemplateIdentity::databaseName
    return listOf(
        setting(PROPERTIES, "quarkus.application.name", service),
        setting(PROPERTIES, "quarkus.smallrye-openapi.info-title", TemplateIdentity::openApiTitle),
        setting(PROPERTIES, "quarkus.smallrye-openapi.info-version", TemplateIdentity::openApiVersion),
        setting(PROPERTIES, "quarkus.mongodb.database", database, "\${MONGODB_DATABASE:${identity.databaseName}}"),
        setting(PROPERTIES, "mp.jwt.verify.issuer", service, "\${JWT_ISSUER:${identity.serviceName}}"),
        setting(ENV, "# MONGODB_DATABASE", database),
        setting(ENV, "# JWT_ISSUER", service),
        setting(ENV, "# JWT_AUDIENCE", service, "${identity.serviceName}-backend"),
    )
}

private fun imageReferences(identity: TemplateIdentity): List<ManagedSetting> {
    fun docker(
        suffix: String,
        imageSuffix: String,
        count: Int,
    ) = ManagedSetting(
        "src/main/docker/Dockerfile.$suffix",
        TemplateIdentity::imageName,
        Regex("""# docker (?:build|run) .*? (\S+)(?: \.)?"""),
        "quarkus/${identity.imageName}$imageSuffix",
        count,
    )

    return listOf(
        docker("jvm", "-jvm", JVM_IMAGE_EXAMPLES),
        docker("legacy-jar", "-legacy-jar", JVM_IMAGE_EXAMPLES),
        docker("native", "", 2),
        docker("native-micro", "", 2),
        ManagedSetting(
            README,
            TemplateIdentity::imageName,
            Regex("""\s*(?:-t|docker image inspect) (\S+):native-arm64 .*"""),
            identity.imageName,
            2,
        ),
    )
}

private fun packageReferences(identity: TemplateIdentity): List<ManagedSetting> {
    val directory = identity.basePackage.replace('.', '/')
    val field = TemplateIdentity::basePackage
    val fixture = "features/auth/infrastructure/Pkcs8RsaPrivateKeyLoaderTest.kt"
    return listOf(
        ManagedSetting(README, field, Regex("""src/main/kotlin/(.+)/"""), directory),
        ManagedSetting(
            README,
            field,
            Regex(""".*`src/test/kotlin/(.+)/architecture/ArchitectureRulesTest[.]kt`.*"""),
            directory,
        ),
        // Commit-prefixed fingerprints deliberately keep their historical paths.
        ManagedSetting(
            ".gitleaksignore",
            field,
            Regex("""(src/test/kotlin/.*):private-key:[0-9]+"""),
            "src/test/kotlin/$directory/$fixture",
            2,
        ),
        ManagedSetting(
            "scripts/ci/aqk15_gitleaks_gate.py",
            field,
            Regex("""\s*'src/test/kotlin/(.+)/features/auth/'"""),
            directory,
        ),
    )
}
