package template.identity

private const val POSITIVE_JWT_ISSUERS = 4
private val packageLine = Regex("""\s*package\s+([\w.]+)\s*""")
private val localImport = Regex("""\s*import\s+([\w.]+\.(?:features\.(?:auth|users)|shared|support)\..*)""")

internal fun IdentityCheck.inspectSources(files: ProjectView) {
    val directory = current.basePackage.replace('.', '/')
    for (tree in listOf("main", "test", "native-test")) {
        val root = "src/$tree/kotlin"
        val sources = files.sources(root)
        if (sources.isEmpty()) inspect(root, TemplateIdentity::basePackage, false)
        for (path in sources) {
            val lines = files.lines(path)
            val expected = path.removePrefix("$root/").substringBeforeLast('/', "").replace('/', '.')
            val declarations = lines.mapNotNull(packageLine::matchEntire)
            val imports = lines.mapNotNull(localImport::matchEntire)
            val consistent =
                path.startsWith("$root/$directory/") &&
                    declarations.singleOrNull()?.groupValues?.get(1) == expected &&
                    imports.all { it.groupValues[1].startsWith("${current.basePackage}.") }
            inspect(path, TemplateIdentity::basePackage, consistent, "MOVE")
        }
    }
    val status = "src/main/kotlin/$directory/shared/health/StatusResource.kt"
    val lines = files.lines(status).map(String::trim)
    val binding = "@ConfigProperty(name = \"quarkus.application.name\") private val applicationName: String,"
    invariant(status, "serviceName", binding in lines && "name = applicationName," in lines)
    for (site in kotlinReferences(current)) {
        inspect(site.path, site.field, site.matches(files.lines(site.path)))
    }
}

internal fun kotlinReferences(identity: TemplateIdentity): List<ManagedSetting> {
    val directory = identity.basePackage.replace('.', '/')
    val main = "src/main/kotlin/$directory"
    val test = "src/test/kotlin/$directory"
    val base = TemplateIdentity::basePackage
    return listOf(
        ManagedSetting(
            "$main/features/auth/cli/BootstrapFirstAdminMain.kt",
            base,
            Regex(""".*-> ([\w.]+)\.features\.users\.domain\.User = .*"""),
            identity.basePackage,
        ),
        ManagedSetting(
            "$test/architecture/ArchitectureRulesTest.kt",
            base,
            Regex("""\s*const val ROOT\s*=\s*"([^"]*)"[ \t]*"""),
            identity.basePackage,
        ),
    ) + issuerReferences(identity, test)
}

private fun issuerReferences(
    identity: TemplateIdentity,
    test: String,
): List<ManagedSetting> {
    fun issuer(
        file: String,
        pattern: String,
        count: Int = 1,
    ) = ManagedSetting("$test/$file.kt", TemplateIdentity::serviceName, Regex(pattern), identity.serviceName, count)

    val profile = """\s*"mp\.jwt\.verify\.issuer" to "([^"]*)","""
    // The negative HTTP cases intentionally issue tokens with a different issuer.
    val positive = """\s*\.issuer\("((?!unexpected-issuer")[^"]*)"\)"""
    val factory = "features/auth/infrastructure/ExternalRsaJwtIssuerFactoryTest"
    val signing = "features/auth/infrastructure/Rs256TokenIssuerTest"
    val policy = """.*JwtTokenPolicy\("([^"]*)", .*"""
    return listOf(
        issuer("support/CredentialProvisioningApiTestProfile", profile),
        issuer("support/UsersApiTestProfile", profile),
        issuer("features/auth/api/UserCredentialResourceJwtTest", positive, POSITIVE_JWT_ISSUERS),
        issuer("features/users/api/UserResourceJwtTest", positive, POSITIVE_JWT_ISSUERS),
        issuer(factory, policy, 2),
        issuer(factory, """.*producer\.tokenIssuer\([^"]*"([^"]*)", "backend", .*""", 2),
        issuer(signing, policy),
        issuer(signing, """\s*issuer: String = "([^"]*)","""),
        issuer(signing, """\s*assertEquals\("([^"]*)", payload\["iss"].*"""),
    )
}
