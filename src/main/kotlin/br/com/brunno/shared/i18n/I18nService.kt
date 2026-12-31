package br.com.brunno.shared.i18n

import io.quarkus.runtime.Startup
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import jakarta.inject.Inject
import jakarta.interceptor.Interceptor
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger
import java.time.Clock
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Validated runtime settings for centralized internationalization (AQK-30). */
data class I18nSettings(
    val defaultLocale: String,
    val supportedLocales: List<String>,
    val autoSeed: Boolean,
    val cacheRefreshSeconds: Long,
    val cacheRefreshEnabled: Boolean = autoSeed,
) {
    val resolver: AcceptLanguageResolver = AcceptLanguageResolver(defaultLocale, supportedLocales)

    init {
        require(cacheRefreshSeconds in MIN_REFRESH_SECONDS..MAX_REFRESH_SECONDS) {
            "app.i18n.cache-refresh-seconds must be between $MIN_REFRESH_SECONDS and $MAX_REFRESH_SECONDS"
        }
    }

    companion object {
        const val MIN_REFRESH_SECONDS = 5L
        const val MAX_REFRESH_SECONDS = 3_600L
        const val DEFAULT_REFRESH_SECONDS = 60L
        const val SYSTEM_SEED_ACTOR = "system:seed"
    }
}

/**
 * Single centralized translation engine for `api-quarkus` (AQK-30).
 *
 * - Loads bundled UTF-8 seed bundles (`i18n/seed_<locale>.properties`) on boot.
 * - When `app.i18n.auto-seed=true` and HTTP is enabled, runs idempotent seeding
 *   into MongoDB `i18n_messages` right after schema migrations without
 *   overwriting texts already edited in the database.
 * - Maintains an in-memory snapshot invalidated immediately on ADMIN writes and
 *   refreshed periodically (`app.i18n.cache-refresh-seconds`). Falls back to
 *   cached/seed texts if MongoDB is temporarily unavailable during error paths.
 */
@ApplicationScoped
class I18nService internal constructor(
    val settings: I18nSettings,
    internal val repository: I18nMessageRepository?,
    internal val usageCheckers: List<I18nUsageChecker>,
    private val clock: Clock,
    private val httpHostEnabled: Boolean,
) {
    @Inject
    constructor(
        @ConfigProperty(name = "app.i18n.default-locale", defaultValue = "en")
        defaultLocale: String,
        @ConfigProperty(name = "app.i18n.supported-locales", defaultValue = "en,pt-BR")
        supportedLocalesCsv: String,
        @ConfigProperty(name = "app.i18n.auto-seed", defaultValue = "false")
        autoSeed: Boolean,
        @ConfigProperty(
            name = "app.i18n.cache-refresh-seconds",
            defaultValue = "${I18nSettings.DEFAULT_REFRESH_SECONDS}",
        )
        cacheRefreshSeconds: Long,
        @ConfigProperty(name = "app.i18n.cache-refresh-enabled", defaultValue = "false")
        cacheRefreshEnabled: Boolean,
        @ConfigProperty(name = "quarkus.http.host-enabled", defaultValue = "true")
        httpHostEnabled: Boolean,
        repositoryInstance: Instance<I18nMessageRepository>,
        usageCheckerInstances: Instance<I18nUsageChecker>,
    ) : this(
        settings =
            I18nSettings(
                defaultLocale = defaultLocale,
                supportedLocales = supportedLocalesCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                autoSeed = autoSeed,
                cacheRefreshSeconds = cacheRefreshSeconds,
                cacheRefreshEnabled = cacheRefreshEnabled || autoSeed,
            ),
        repository = if (repositoryInstance.isResolvable) repositoryInstance.get() else null,
        usageCheckers = usageCheckerInstances.toList(),
        clock = Clock.systemUTC(),
        httpHostEnabled = httpHostEnabled,
    )

    private val seedMessages: Map<String, Map<String, String>> =
        I18nSeedLoader.load(settings.supportedLocales).also { loaded ->
            require(loaded[MessageKeys.ERROR_COMMON_INTERNAL]?.containsKey(settings.defaultLocale) == true) {
                "Missing required bundled i18n seed for default locale (${settings.defaultLocale})"
            }
        }

    private val cache = I18nCache(seedMessages)

    private val schedulerDelegate =
        lazy {
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "i18n-cache-refresh").apply { isDaemon = true }
            }
        }
    private val scheduler: ScheduledExecutorService by schedulerDelegate

    @Startup(STARTUP_PRIORITY)
    fun initialize() {
        I18nMessages.register(this)
        val repo = repository ?: return
        if (!httpHostEnabled) {
            log.info("I18n startup seeding and refresh skipped because HTTP server is disabled")
            return
        }
        if (settings.autoSeed) {
            val now = clock.instant()
            val seedEntries =
                seedMessages.map { (key, translations) ->
                    I18nEntry(
                        key = key,
                        translations = translations,
                        system = true,
                        updatedAt = now,
                        updatedBy = I18nSettings.SYSTEM_SEED_ACTOR,
                    )
                }
            val updated = repo.seedMissing(seedEntries, now)
            log.infof("I18n seed verified (keys=%d, insertedOrUpdated=%d)", seedEntries.size, updated)
        }
        if (settings.cacheRefreshEnabled) {
            refreshCacheFromDatabase()
            scheduler.scheduleWithFixedDelay(
                {
                    runCatching { refreshCacheFromDatabase() }
                        .onFailure { failure ->
                            log.warnf("I18n cache refresh failed (exception=%s)", failure.javaClass.simpleName)
                        }
                },
                settings.cacheRefreshSeconds,
                settings.cacheRefreshSeconds,
                TimeUnit.SECONDS,
            )
        }
    }

    @PreDestroy
    fun shutdown() {
        if (schedulerDelegate.isInitialized()) {
            scheduler.shutdownNow()
        }
        I18nMessages.register(null)
    }

    fun resolveLocale(acceptLanguage: String?): String = settings.resolver.resolve(acceptLanguage)

    fun translate(
        key: String,
        locale: String,
        args: Map<String, String> = emptyMap(),
    ): String {
        val current = cache.get()
        val entry = current[key] ?: seedMessages[key]
        val resolved = settings.resolver.resolve(locale)
        val base = resolved.substringBefore('-')
        val raw =
            entry?.get(resolved)
                ?: entry?.get(base)
                ?: entry?.entries?.firstOrNull { it.key.substringBefore('-').equals(base, ignoreCase = true) }?.value
                ?: entry?.get(settings.defaultLocale)
                ?: run {
                    log.warnf("Missing i18n translation key (key=%s, locale=%s)", key, resolved)
                    if (key.startsWith("error.")) {
                        seedMessages[MessageKeys.ERROR_COMMON_INTERNAL]?.get(resolved)
                            ?: seedMessages[MessageKeys.ERROR_COMMON_INTERNAL]?.get(settings.defaultLocale)
                            ?: ""
                    } else {
                        ""
                    }
                }
        return I18nValidation.interpolate(raw, args)
    }

    fun hasKey(key: String): Boolean {
        val normalized = I18nValidation.requireKey(key)
        val repo = repository
        return if (repo != null) {
            repo.findByKey(normalized)?.translations?.containsKey(settings.defaultLocale) == true
        } else {
            cache.get()[normalized]?.containsKey(settings.defaultLocale) == true
        }
    }

    fun listEntries(): List<I18nEntry> = requireRepository().findAll().sortedBy { it.key }

    fun getEntry(key: String): I18nEntry {
        val normalized = I18nValidation.requireKey(key)
        return requireRepository().findByKey(normalized) ?: throw I18nKeyNotFoundException()
    }

    fun upsertEntry(
        key: String,
        translations: Map<String, String?>,
        actorId: UUID,
    ): I18nEntry {
        val normalizedKey = I18nValidation.requireKey(key)
        val normalizedTranslations = I18nValidation.requireTranslations(translations, settings.defaultLocale)
        val repo = requireRepository()
        val existing = repo.findByKey(normalizedKey)
        val saved =
            repo.save(
                I18nEntry(
                    key = normalizedKey,
                    translations = normalizedTranslations,
                    system = existing?.system ?: seedMessages.containsKey(normalizedKey),
                    updatedAt = clock.instant(),
                    updatedBy = actorId.toString(),
                ),
            )
        cache.put(saved.key, saved.translations)
        return saved
    }

    fun deleteEntry(key: String) {
        val normalizedKey = I18nValidation.requireKey(key)
        val repo = requireRepository()
        val existing = repo.findByKey(normalizedKey)
        val failure: RuntimeException? =
            when {
                existing == null -> I18nKeyNotFoundException()
                existing.system || usageCheckers.any { it.isKeyInUse(normalizedKey) } -> I18nKeyInUseException()
                !repo.deleteByKey(normalizedKey) -> I18nKeyNotFoundException()
                else -> null
            }
        if (failure != null) throw failure
        cache.remove(normalizedKey)
    }

    internal fun refreshCacheFromDatabase() {
        val repo = repository ?: return
        val generation = cache.generation()
        cache.replaceIfUnchanged(generation, repo.findAll())
    }

    private fun requireRepository(): I18nMessageRepository = repository ?: error("I18n repository is not available")

    private companion object {
        const val STARTUP_PRIORITY = Interceptor.Priority.APPLICATION + 150
        val log: Logger = Logger.getLogger(I18nService::class.java)
    }
}

private class I18nCache(
    private val seedMessages: Map<String, Map<String, String>>,
) {
    private val snapshot = AtomicReference(seedMessages)
    private val writeGeneration = AtomicLong(0L)

    fun get(): Map<String, Map<String, String>> = snapshot.get()

    fun generation(): Long = writeGeneration.get()

    @Synchronized
    fun replaceIfUnchanged(
        expectedGeneration: Long,
        entries: List<I18nEntry>,
    ) {
        if (writeGeneration.get() != expectedGeneration) return
        val merged = LinkedHashMap<String, Map<String, String>>(seedMessages)
        for (entry in entries) {
            merged[entry.key] = entry.translations
        }
        snapshot.set(merged)
    }

    @Synchronized
    fun put(
        key: String,
        translations: Map<String, String>,
    ) {
        writeGeneration.incrementAndGet()
        snapshot.updateAndGet { prev -> prev + (key to translations) }
    }

    @Synchronized
    fun remove(key: String) {
        writeGeneration.incrementAndGet()
        snapshot.updateAndGet { prev ->
            val fallback = seedMessages[key]
            if (fallback != null) prev + (key to fallback) else prev - key
        }
    }
}

internal fun I18nService.countEntries(): Long {
    val repo = repository ?: error("I18n repository is not available")
    return repo.countAll()
}

internal fun I18nService.findUsages(key: String): List<I18nUsageReference> {
    val result = mutableListOf<I18nUsageReference>()
    for (checker in usageCheckers) {
        result += checker.findUsages(key)
    }
    return result
}

internal fun I18nService.findAllUsages(): Map<String, List<I18nUsageReference>> {
    val merged = LinkedHashMap<String, MutableList<I18nUsageReference>>()
    for (checker in usageCheckers) {
        for ((key, refs) in checker.findAllUsages()) {
            merged.getOrPut(key) { mutableListOf() }.addAll(refs)
        }
    }
    return merged
}
