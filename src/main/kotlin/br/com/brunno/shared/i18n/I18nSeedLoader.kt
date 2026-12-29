package br.com.brunno.shared.i18n

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties

/**
 * Loads UTF-8 seed bundles (`i18n/seed_<locale>.properties`) bundled in the
 * application classpath (including Native Image builds via
 * `quarkus.native.resources.includes`).
 */
object I18nSeedLoader {
    fun load(supportedLocales: List<String>): Map<String, Map<String, String>> {
        val byKey = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for (rawLocale in supportedLocales) {
            val locale = I18nValidation.requireLocale(rawLocale)
            val resourcePath = resourcePathFor(locale)
            val stream =
                I18nSeedLoader::class.java.classLoader.getResourceAsStream(resourcePath)
                    ?: continue
            val props = Properties()
            stream.use { input ->
                InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
                    props.load(reader)
                }
            }
            for ((rawKey, rawValue) in props) {
                val key = I18nValidation.requireKey(rawKey.toString())
                val text = rawValue.toString().trim()
                if (text.isNotEmpty()) {
                    byKey.getOrPut(key) { LinkedHashMap() }[locale] = text
                }
            }
        }
        return byKey.mapValues { (_, value) -> value.toMap() }
    }

    private fun resourcePathFor(locale: String): String = "i18n/seed_${locale.replace('-', '_')}.properties"
}

/**
 * Static bridge used by zero-arg JAX-RS ExceptionMappers and Vert.x security
 * abort paths (AQK-26) to resolve texts through the single centralized i18n
 * dictionary without requiring CDI injection in unit tests.
 */
object I18nMessages {
    private val defaultResolver = AcceptLanguageResolver("en", listOf("en", "pt-BR"))
    private val defaultSeed: Map<String, Map<String, String>> by lazy {
        I18nSeedLoader.load(defaultResolver.supportedLocales)
    }

    @Volatile
    private var activeService: I18nService? = null

    fun register(service: I18nService?) {
        activeService = service
    }

    fun resolveLocale(acceptLanguage: String?): String =
        activeService?.resolveLocale(acceptLanguage) ?: defaultResolver.resolve(acceptLanguage)

    fun translate(
        key: String,
        locale: String = "en",
        args: Map<String, String> = emptyMap(),
    ): String {
        val active = activeService
        return if (active != null) {
            active.translate(key, locale, args)
        } else {
            val resolved = defaultResolver.resolve(locale)
            val base = resolved.substringBefore('-')
            val entry = defaultSeed[key]
            val raw =
                entry?.get(resolved)
                    ?: entry?.get(base)
                    ?: entry
                        ?.entries
                        ?.firstOrNull { it.key.substringBefore('-').equals(base, ignoreCase = true) }
                        ?.value
                    ?: entry?.get(defaultResolver.defaultLocale)
                    ?: if (key.startsWith("error.")) {
                        defaultSeed[MessageKeys.ERROR_COMMON_INTERNAL]?.get(resolved)
                            ?: defaultSeed[MessageKeys.ERROR_COMMON_INTERNAL]?.get("en")
                            ?: ""
                    } else {
                        ""
                    }
            I18nValidation.interpolate(raw, args)
        }
    }
}
