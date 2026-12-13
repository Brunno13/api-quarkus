package template.identity

import java.nio.file.Files
import java.nio.file.Path

/** Minimal, independent example of the starter layout. No reads from the developer's checkout. */
internal class CheckFixture(
    private val directory: Path,
    private val name: String = "catalog",
) {
    private val service = "$name-api"
    private val base = "org.sample.$name"
    private val pkg = base.replace('.', '/')
    private val image = "$name-server"

    val manifest =
        """
        {
          "serviceName":"$service",
          "gradleGroup":"org.$name",
          "projectVersion":"2.0.0-SNAPSHOT",
          "basePackage":"$base",
          "openApiTitle":"$name API",
          "openApiVersion":"1.1.0",
          "imageName":"$image",
          "databaseName":"${name}_data"
        }
        """.trimIndent()

    fun create() {
        put(MANIFEST, manifest)
        put("settings.gradle.kts", "rootProject.name = \"$service\"")
        put("build.gradle.kts", "group = \"org.$name\"\nversion = \"2.0.0-SNAPSHOT\"\n    group = \"verification\"")
        put(".env.example", "# JWT_ISSUER=$service\n# JWT_AUDIENCE=$service-backend\n# MONGODB_DATABASE=${name}_data")
        put(
            "src/main/resources/application.properties",
            """
            quarkus.application.name=$service
            quarkus.smallrye-openapi.info-title=$name API
            quarkus.smallrye-openapi.info-version=1.1.0
            quarkus.mongodb.database=${'$'}{MONGODB_DATABASE:${name}_data}
            mp.jwt.verify.issuer=${'$'}{JWT_ISSUER:$service}
            %prod.mp.jwt.verify.issuer=${'$'}{JWT_ISSUER}
            %prod.mp.jwt.verify.audiences=${'$'}{JWT_AUDIENCE}
            """.trimIndent(),
        )
        examples()
        kotlinSources()
        put("scripts/ci/aqk15_gitleaks_gate.py", "    'src/test/kotlin/$pkg/features/auth/'")
        val path = "src/test/kotlin/$pkg/features/auth/infrastructure/Pkcs8RsaPrivateKeyLoaderTest.kt"
        val history = "old:src/test/kotlin/old/Test.kt:private-key:1"
        put(".gitleaksignore", "$path:private-key:75\n$path:private-key:108\n$history")
    }

    fun put(
        path: String,
        contents: String,
    ) {
        val file = directory.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, contents)
    }

    private fun examples() {
        put(
            "README.md",
            "src/main/kotlin/$pkg/\n`src/test/kotlin/$pkg/architecture/ArchitectureRulesTest.kt`\n" +
                "-t $image:native-arm64 \\\ndocker image inspect $image:native-arm64 \\",
        )
        for (variant in listOf("jvm", "legacy-jar", "native", "native-micro")) {
            val jvm = !variant.startsWith("native")
            val tag = if (jvm) "$image-$variant" else image
            val run = "# docker run --rm quarkus/$tag\n"
            val lines = "# docker build -t quarkus/$tag .\n" + run.repeat(if (jvm) 2 else 1)
            put("src/main/docker/Dockerfile.$variant", lines)
        }
    }

    private fun kotlinSources() {
        fun source(
            tree: String,
            path: String,
            code: String,
        ) {
            val suffix = path.substringBeforeLast('/', "").replace('/', '.')
            val declaration = if (suffix.isEmpty()) base else "$base.$suffix"
            put("src/$tree/kotlin/$pkg/$path.kt", "\npackage $declaration\n$code")
        }
        val binding = "@ConfigProperty(name = \"quarkus.application.name\") private val applicationName: String,"
        source("main", "shared/health/StatusResource", "$binding\nname = applicationName,")
        val bootstrap = "val user: () -> $base.features.users.domain.User = {}"
        source("main", "features/auth/cli/BootstrapFirstAdminMain", bootstrap)
        source("test", "architecture/ArchitectureRulesTest", "const val ROOT = \"$base\"")
        source("native-test", "Smoke", "import $base.shared.health.StatusResource")
        val profile = "\"mp.jwt.verify.issuer\" to \"$service\","
        source("test", "support/CredentialProvisioningApiTestProfile", profile)
        source("test", "support/UsersApiTestProfile", profile)
        val jwts = ".issuer(\"$service\")\n".repeat(4) + ".issuer(\"unexpected-issuer\")"
        source("test", "features/auth/api/UserCredentialResourceJwtTest", jwts)
        source("test", "features/users/api/UserResourceJwtTest", jwts)
        val auth = "features/auth/infrastructure"
        val policy = "JwtTokenPolicy(\"$service\", \"backend\")\n"
        val producer = "producer.tokenIssuer(first, second, \"$service\", \"backend\", ttl)\n"
        source("test", "$auth/ExternalRsaJwtIssuerFactoryTest", (policy + producer).repeat(2))
        source(
            "test",
            "$auth/Rs256TokenIssuerTest",
            policy + "issuer: String = \"$service\",\nassertEquals(\"$service\", payload[\"iss\"].asText())",
        )
    }
}
