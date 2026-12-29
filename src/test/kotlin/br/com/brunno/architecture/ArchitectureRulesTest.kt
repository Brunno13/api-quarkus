package br.com.brunno.architecture

import br.com.brunno.shared.features.RequiresFeature
import br.com.brunno.shared.http.HttpRateLimitQuota
import br.com.brunno.shared.http.RateLimit
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import jakarta.ws.rs.Path
import jakarta.ws.rs.ext.Provider
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * AQK-16: architectural boundaries of authored production code.
 *
 * Auth may consume users.domain and users.application's validation exception.
 * Shared error mappers may consume feature exceptions, but never HTTP adapters
 * or persistence implementations from those features.
 */
class ArchitectureRulesTest {
    @Test
    fun `ARCH000 required production packages are present`() {
        val packages =
            productionClasses
                .map { it.packageName }
                .toSet()

        for (required in REQUIRED_PACKAGES) {
            assertTrue(required in packages, "Missing production package: $required")
        }
    }

    @Test
    fun `ARCH001 domain must not depend on outer layers`() {
        assertNoDependencies(
            sources = DOMAIN_PACKAGES,
            forbidden =
                arrayOf(
                    "$ROOT.features.auth.api..",
                    "$ROOT.features.auth.application..",
                    "$ROOT.features.auth.cli..",
                    "$ROOT.features.auth.infrastructure..",
                    "$ROOT.features.users.api..",
                    "$ROOT.features.users.application..",
                    "$ROOT.features.users.infrastructure..",
                    "$ROOT.features.modules.api..",
                    "$ROOT.features.modules.application..",
                    "$ROOT.features.modules.infrastructure..",
                    "$ROOT.shared..",
                ),
        )
    }

    @Test
    fun `ARCH002 domain must not depend on frameworks or persistence`() {
        assertNoDependencies(
            sources = DOMAIN_PACKAGES,
            forbidden =
                arrayOf(
                    "com.mongodb..",
                    "io.quarkus..",
                    "io.smallrye..",
                    "io.vertx..",
                    "jakarta..",
                    "org.bson..",
                    "org.eclipse.microprofile..",
                ),
        )
    }

    @Test
    fun `ARCH003 application must not depend on adapters`() {
        assertNoDependencies(
            sources =
                arrayOf(
                    "$ROOT.features.auth.application..",
                    "$ROOT.features.users.application..",
                    "$ROOT.features.modules.application..",
                ),
            forbidden =
                arrayOf(
                    "$ROOT.features.auth.api..",
                    "$ROOT.features.auth.cli..",
                    "$ROOT.features.auth.infrastructure..",
                    "$ROOT.features.users.api..",
                    "$ROOT.features.users.infrastructure..",
                    "$ROOT.features.modules.api..",
                    "$ROOT.features.modules.infrastructure..",
                    "$ROOT.shared..",
                ),
        )
    }

    @Test
    fun `ARCH004 users must not depend on auth`() {
        assertNoDependencies(
            sources = arrayOf("$ROOT.features.users.."),
            forbidden = arrayOf("$ROOT.features.auth..", "$ROOT.features.modules.."),
        )
        assertNoDependencies(
            sources = arrayOf("$ROOT.features.modules.."),
            forbidden = arrayOf("$ROOT.features.auth..", "$ROOT.features.users.."),
        )
    }

    @Test
    fun `ARCH005 auth must not depend on users adapters`() {
        assertNoDependencies(
            sources = arrayOf("$ROOT.features.auth.."),
            forbidden =
                arrayOf(
                    "$ROOT.features.users.api..",
                    "$ROOT.features.users.infrastructure..",
                    "$ROOT.features.modules.api..",
                    "$ROOT.features.modules.infrastructure..",
                ),
        )
    }

    @Test
    fun `ARCH006 shared must not depend on feature adapters`() {
        assertNoDependencies(
            sources = arrayOf("$ROOT.shared.."),
            forbidden =
                arrayOf(
                    "$ROOT.features.auth.api..",
                    "$ROOT.features.auth.cli..",
                    "$ROOT.features.auth.infrastructure..",
                    "$ROOT.features.users.api..",
                    "$ROOT.features.users.infrastructure..",
                    "$ROOT.features.modules.api..",
                    "$ROOT.features.modules.infrastructure..",
                ),
        )
    }

    @Test
    fun `ARCH007 business feature resources must declare valid RequiresFeature gate`() {
        val violations = mutableListOf<String>()
        for (javaClass in productionClasses) {
            val isResource = javaClass.isAnnotatedWith(Path::class.java)
            val pkg = javaClass.packageName
            if (isResource && pkg.startsWith("$ROOT.features.") && pkg.endsWith(".api")) {
                val featureName = pkg.removePrefix("$ROOT.features.").substringBefore('.')
                if (featureName !in CORE_FEATURES && !javaClass.isAnnotatedWith(RequiresFeature::class.java)) {
                    violations += "${javaClass.fullName}: missing class-level @RequiresFeature"
                }
            }
            if (!javaClass.isAnnotatedWith(Provider::class.java) &&
                javaClass.isAnnotatedWith(RequiresFeature::class.java)
            ) {
                val value = javaClass.getAnnotationOfType(RequiresFeature::class.java).value.trim()
                if (!FEATURE_SLUG.matches(value)) {
                    violations += "${javaClass.fullName}: invalid @RequiresFeature value '$value'"
                }
            }
            for (method in javaClass.methods) {
                if (method.isAnnotatedWith(RequiresFeature::class.java)) {
                    val value = method.getAnnotationOfType(RequiresFeature::class.java).value.trim()
                    if (!FEATURE_SLUG.matches(value)) {
                        violations += "${method.fullName}: invalid @RequiresFeature value '$value'"
                    }
                }
            }
        }
        assertFalse(violations.isNotEmpty(), violations.joinToString("\n"))
    }

    @Test
    fun `ARCH008 RateLimit annotations must declare positive quota and valid window`() {
        val violations = mutableListOf<String>()
        for (javaClass in productionClasses) {
            if (javaClass.isAnnotatedWith(RateLimit::class.java)) {
                val limit = javaClass.getAnnotationOfType(RateLimit::class.java)
                if (limit.maxRequests <= 0 ||
                    limit.windowSeconds !in HttpRateLimitQuota.MIN_WINDOW_SECONDS..HttpRateLimitQuota.MAX_WINDOW_SECONDS
                ) {
                    violations +=
                        "${javaClass.fullName}: invalid @RateLimit(${limit.maxRequests}, ${limit.windowSeconds})"
                }
            }
            for (method in javaClass.methods) {
                if (method.isAnnotatedWith(RateLimit::class.java)) {
                    val limit = method.getAnnotationOfType(RateLimit::class.java)
                    if (limit.maxRequests <= 0 ||
                        limit.windowSeconds !in
                        HttpRateLimitQuota.MIN_WINDOW_SECONDS..HttpRateLimitQuota.MAX_WINDOW_SECONDS
                    ) {
                        violations +=
                            "${method.fullName}: invalid @RateLimit(${limit.maxRequests}, ${limit.windowSeconds})"
                    }
                }
            }
        }
        assertFalse(violations.isNotEmpty(), violations.joinToString("\n"))
    }

    private fun assertNoDependencies(
        sources: Array<String>,
        forbidden: Array<String>,
    ) {
        noClasses()
            .that()
            .resideInAnyPackage(*sources)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*forbidden)
            .check(productionClasses)
    }

    private companion object {
        const val ROOT = "br.com.brunno"
        val CORE_FEATURES = setOf("auth", "users", "modules")
        val FEATURE_SLUG = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

        val DOMAIN_PACKAGES =
            arrayOf(
                "$ROOT.features.auth.domain..",
                "$ROOT.features.users.domain..",
                "$ROOT.features.modules.domain..",
            )

        val REQUIRED_PACKAGES =
            setOf(
                "$ROOT.features.auth.api",
                "$ROOT.features.auth.application",
                "$ROOT.features.auth.cli",
                "$ROOT.features.auth.domain",
                "$ROOT.features.auth.infrastructure",
                "$ROOT.features.users.api",
                "$ROOT.features.users.application",
                "$ROOT.features.users.domain",
                "$ROOT.features.users.infrastructure",
                "$ROOT.features.modules.api",
                "$ROOT.features.modules.application",
                "$ROOT.features.modules.domain",
                "$ROOT.features.modules.infrastructure",
                "$ROOT.shared.error",
                "$ROOT.shared.features",
                "$ROOT.shared.health",
                "$ROOT.shared.http",
                "$ROOT.shared.i18n",
            )

        val productionClasses by lazy {
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .withImportOption(ImportOption.DoNotIncludeJars())
                .importPackages(ROOT)
        }
    }
}
