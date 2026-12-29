package br.com.brunno.shared.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class I18nUnitTest {
    private val now = Instant.parse("2026-12-28T23:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val adminId = UUID.fromString("00000000-0000-0000-0000-000000000801")

    @Test
    fun `AcceptLanguageResolver handles exact, base, quality weights, malformed and default fallback`() {
        val resolver = AcceptLanguageResolver("en", listOf("en", "pt-BR"))
        assertEquals("en", resolver.resolve(null))
        assertEquals("en", resolver.resolve("   "))
        assertEquals("pt-BR", resolver.resolve("pt-BR"))
        assertEquals("pt-BR", resolver.resolve("pt_br"))
        assertEquals("pt-BR", resolver.resolve("pt"))
        assertEquals("pt-BR", resolver.resolve("fr-FR, pt;q=0.8, en;q=0.5"))
        assertEquals("en", resolver.resolve("es-ES, fr;q=0.9"))
        assertEquals("en", resolver.resolve("pt-BR;q=0, en;q=0.1"))
        assertEquals("en", resolver.resolve("pt-BR;q=invalid, en;q=0.5"))
        assertEquals("en", resolver.resolve("pt-BR; q = 0, en;q=0.5"))
        assertEquals("pt-BR", resolver.resolve("pt-Latn-BR"))
        assertEquals("en", resolver.resolve("zh-Hans-CN"))
        assertEquals("en", resolver.resolve("x".repeat(500)))
    }

    @Test
    fun `I18nValidation validates keys, locale normalization, required default and placeholders`() {
        assertEquals("group.daily.title", I18nValidation.requireKey(" group.daily.title "))
        assertThrows(InvalidI18nDataException::class.java) { I18nValidation.requireKey("Invalid Key") }
        assertThrows(InvalidI18nDataException::class.java) { I18nValidation.requireKey("single") }
        assertEquals("pt-BR", I18nValidation.normalizeLocale("pt_br"))
        assertThrows(InvalidI18nDataException::class.java) {
            I18nValidation.requireTranslations(mapOf("pt-BR" to "Somente PT"), "en")
        }
        assertThrows(InvalidI18nDataException::class.java) {
            I18nValidation.requireTranslations(mapOf("en" to "A", "EN" to "B"), "en")
        }
        assertThrows(InvalidI18nDataException::class.java) {
            I18nValidation.requireTranslations(mapOf("en" to "Line1\nLine2"), "en")
        }
        assertThrows(InvalidI18nDataException::class.java) {
            I18nValidation.requireTranslations(mapOf("en" to "Bad\u0000Text"), "en")
        }
        assertThrows(InvalidI18nDataException::class.java) {
            I18nValidation.requireTranslations(mapOf("en" to null), "en")
        }
        assertEquals(
            "Hello Brunno (3)",
            I18nValidation.interpolate("Hello {name} ({count})", mapOf("name" to "Brunno", "count" to "3")),
        )
    }

    @Test
    fun `seed bundles contain matching en and pt-BR keys`() {
        val seed = I18nSeedLoader.load(listOf("en", "pt-BR"))
        assertTrue(seed.containsKey(MessageKeys.ERROR_SESSION_REVOKED))
        assertTrue(seed.containsKey(MessageKeys.ERROR_FEATURE_DISABLED))
        assertTrue(seed.containsKey(MessageKeys.ERROR_COMMON_RATE_LIMIT_EXCEEDED))
        for ((key, map) in seed) {
            assertTrue(map.containsKey("en"), "Missing en seed for $key")
            assertTrue(map.containsKey("pt-BR"), "Missing pt-BR seed for $key")
        }
    }

    @Test
    fun `I18nService seeds without overwriting, protects system and in-use keys and updates cache`() {
        val store = FakeI18nRepo()
        store.save(
            I18nEntry(
                key = MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS,
                translations = mapOf("en" to "Custom English"),
                system = true,
                updatedAt = now,
                updatedBy = "admin",
            ),
        )
        val settings = I18nSettings("en", listOf("en", "pt-BR"), autoSeed = true, cacheRefreshSeconds = 60L)
        val service =
            I18nService(
                settings = settings,
                repository = store,
                usageCheckers = listOf(I18nUsageChecker { key -> key == "group.daily.title" }),
                clock = clock,
                httpHostEnabled = true,
            )
        service.initialize()
        try {
            assertEquals("Custom English", service.translate(MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS, "en"))
            assertEquals(
                "Credenciais inválidas",
                service.translate(MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS, "pt-BR"),
            )
            assertEquals(
                "Credenciais inválidas",
                service.translate(MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS, "pt"),
            )
            assertEquals("", service.translate("missing.ui.title", "pt-BR"))
            assertEquals("Falha ao processar a requisição", service.translate("error.missing.code", "pt-BR"))

            assertThrows(I18nKeyInUseException::class.java) {
                service.deleteEntry(MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS)
            }
            service.upsertEntry("group.daily.title", mapOf("en" to "Daily", "pt-BR" to "Dia a dia"), adminId)
            assertEquals("Dia a dia", service.translate("group.daily.title", "pt-BR"))
            assertThrows(I18nKeyInUseException::class.java) {
                service.deleteEntry("group.daily.title")
            }

            service.upsertEntry("custom.temp.key", mapOf("en" to "Temp", "pt-BR" to "Temp PT"), adminId)
            assertTrue(service.hasKey("custom.temp.key"))
            service.deleteEntry("custom.temp.key")
            assertFalse(service.hasKey("custom.temp.key"))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `I18nService loads DB cache when autoSeed is disabled and cacheRefreshEnabled is true`() {
        val store = FakeI18nRepo()
        store.save(
            I18nEntry(
                key = "group.manual.title",
                translations = mapOf("en" to "Manual", "pt-BR" to "Manual PT"),
                system = false,
                updatedAt = now,
                updatedBy = adminId.toString(),
            ),
        )
        val settings =
            I18nSettings(
                defaultLocale = "en",
                supportedLocales = listOf("en", "pt-BR"),
                autoSeed = false,
                cacheRefreshSeconds = 60L,
                cacheRefreshEnabled = true,
            )
        val service = I18nService(settings, store, emptyList(), clock, httpHostEnabled = true)
        service.initialize()
        try {
            assertEquals("Manual PT", service.translate("group.manual.title", "pt-BR"))
            assertEquals(1, store.findAll().size)
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `I18nService fails fast when default locale has no bundled seed`() {
        val settings = I18nSettings("fr", listOf("fr"), autoSeed = false, cacheRefreshSeconds = 60L)
        assertThrows(IllegalArgumentException::class.java) {
            I18nService(settings, null, emptyList(), clock, httpHostEnabled = true)
        }
    }

    private class FakeI18nRepo : I18nMessageRepository {
        private val items = LinkedHashMap<String, I18nEntry>()

        override fun findAll(): List<I18nEntry> = items.values.toList()

        override fun findByKey(key: String): I18nEntry? = items[key]

        override fun save(entry: I18nEntry): I18nEntry = entry.also { items[it.key] = it }

        override fun seedMissing(
            entries: List<I18nEntry>,
            now: Instant,
        ): Int {
            var changed = 0
            for (entry in entries) {
                val prev = items[entry.key]
                if (prev == null) {
                    items[entry.key] = entry
                    changed += 1
                } else {
                    val merged = prev.translations.toMutableMap()
                    var touched = false
                    for ((loc, text) in entry.translations) {
                        if (!merged.containsKey(loc)) {
                            merged[loc] = text
                            touched = true
                        }
                    }
                    if (touched) {
                        items[entry.key] = prev.copy(translations = merged)
                        changed += 1
                    }
                }
            }
            return changed
        }

        override fun deleteByKey(key: String): Boolean = items.remove(key) != null
    }
}
