package br.com.brunno.features.modules.infrastructure

import br.com.brunno.features.modules.application.EvaluateFeatureAccessUseCase
import br.com.brunno.features.modules.application.FeatureI18nKeyDirectory
import br.com.brunno.features.modules.application.FeatureSummarySource
import br.com.brunno.features.modules.application.FeatureUserLookup
import br.com.brunno.features.modules.application.ModuleUserSummary
import br.com.brunno.features.modules.domain.FeatureAccessOutcome
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.shared.admin.SystemCatalogStats
import br.com.brunno.shared.admin.SystemCatalogStatsProvider
import br.com.brunno.shared.admin.SystemFeatureCounts
import br.com.brunno.shared.features.FeatureAccessDecision
import br.com.brunno.shared.features.FeatureAccessEvaluator
import br.com.brunno.shared.features.FeatureSummaryProvider
import br.com.brunno.shared.features.FeatureUserDirectory
import br.com.brunno.shared.i18n.I18nService
import br.com.brunno.shared.i18n.I18nUsageChecker
import br.com.brunno.shared.i18n.I18nUsageReference
import io.quarkus.arc.DefaultBean
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.runtime.Startup
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.context.Dependent
import jakarta.enterprise.inject.Instance
import jakarta.enterprise.inject.Produces
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

@Dependent
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class ModuleClockProducer {
    @Produces
    @DefaultBean
    @Singleton
    fun moduleClock(): Clock = Clock.systemUTC()
}

/**
 * Indexes every [FeatureSummaryProvider] at startup (rejecting duplicate or
 * invalid feature IDs before serving traffic) and invokes them on a bounded
 * executor so a slow provider degrades only its own widget or badge.
 */
@Startup
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class CdiFeatureSummarySource internal constructor(
    providers: List<FeatureSummaryProvider>,
    private val timeoutMillis: Long,
) : FeatureSummarySource {
    @Inject
    constructor(
        providers: Instance<FeatureSummaryProvider>,
        @ConfigProperty(name = "app.features.summary-provider-timeout-ms", defaultValue = "2000")
        timeoutMillis: Long,
    ) : this(providers.toList(), timeoutMillis)

    private val providersByFeatureId: Map<String, FeatureSummaryProvider> =
        buildMap {
            require(timeoutMillis in 1..MAX_TIMEOUT_MILLIS) { "Invalid app.features.summary-provider-timeout-ms" }
            for (provider in providers) {
                val featureId = FeatureValidation.requireSlug(provider.featureId, "featureId")
                val previous = put(featureId, provider)
                require(previous == null) { "Duplicate FeatureSummaryProvider for featureId=$featureId" }
            }
        }

    private val executorDelegate =
        lazy {
            val counter = AtomicInteger()
            ThreadPoolExecutor(
                PROVIDER_THREADS,
                PROVIDER_THREADS,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(PROVIDER_QUEUE_CAPACITY),
                { task ->
                    Thread(task, "feature-summary-provider-${counter.incrementAndGet()}").apply { isDaemon = true }
                },
                ThreadPoolExecutor.AbortPolicy(),
            )
        }
    private val executor: ExecutorService by executorDelegate

    override fun hasProvider(featureId: String): Boolean = featureId in providersByFeatureId

    override fun badgeFor(
        featureId: String,
        userId: UUID,
    ): Pair<Int?, String?> =
        providersByFeatureId[featureId]?.let { provider ->
            withTimeout {
                val count = provider.badgeCountFor(userId)
                count to count?.let { provider.badgeToneFor(userId) }
            }
        } ?: (null to null)

    override fun summarizeFor(
        featureId: String,
        userId: UUID,
    ): FeatureSummarySource.LiveSummary? = summarizeFor(featureId, userId, "en")

    override fun summarizeFor(
        featureId: String,
        userId: UUID,
        locale: String,
    ): FeatureSummarySource.LiveSummary? =
        providersByFeatureId[featureId]?.let { provider ->
            withTimeout { provider.summarizeFor(userId, locale) }?.let { snap ->
                FeatureSummarySource.LiveSummary(
                    schemaVersion = snap.schemaVersion,
                    badgeCount = snap.badgeCount,
                    badgeTone = snap.badgeTone,
                    updatedAt = snap.updatedAt,
                    summary = snap.summary,
                )
            }
        }

    @PreDestroy
    fun shutdown() {
        if (executorDelegate.isInitialized()) executor.shutdownNow()
    }

    private fun <T> withTimeout(call: () -> T): T {
        val future = executor.submit<T> { call() }
        return runCatching { future.get(timeoutMillis, TimeUnit.MILLISECONDS) }.getOrElse { failure ->
            throw unwrapProviderFailure(future, failure)
        }
    }

    private fun unwrapProviderFailure(
        future: java.util.concurrent.Future<*>,
        failure: Throwable,
    ): Throwable =
        when (failure) {
            is InterruptedException -> {
                future.cancel(true)
                Thread.currentThread().interrupt()
                failure
            }

            is TimeoutException -> {
                future.cancel(true)
                failure
            }

            is ExecutionException -> {
                failure.cause ?: failure
            }

            else -> {
                failure
            }
        }

    private companion object {
        const val PROVIDER_THREADS = 8
        const val PROVIDER_QUEUE_CAPACITY = 32
        const val MAX_TIMEOUT_MILLIS = 30_000L
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class DefaultFeatureAccessEvaluator(
    private val evaluateFeatureAccessUseCase: EvaluateFeatureAccessUseCase,
) : FeatureAccessEvaluator {
    override fun evaluate(
        featureId: String,
        userId: UUID,
        roles: Set<String>,
    ): FeatureAccessDecision =
        when (evaluateFeatureAccessUseCase.evaluate(featureId, userId, roles)) {
            FeatureAccessOutcome.ALLOWED -> FeatureAccessDecision.ALLOWED
            FeatureAccessOutcome.DISABLED -> FeatureAccessDecision.DISABLED
            FeatureAccessOutcome.ACCESS_DENIED -> FeatureAccessDecision.ACCESS_DENIED
        }
}

/** Fails closed when no user directory is available instead of granting blindly. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class SharedFeatureUserLookup(
    private val directory: Instance<FeatureUserDirectory>,
) : FeatureUserLookup {
    override fun exists(userId: UUID): Boolean {
        check(directory.isResolvable) { "FeatureUserDirectory is not available" }
        return directory.get().exists(userId)
    }

    override fun findSummariesByIds(userIds: Set<UUID>): Map<UUID, ModuleUserSummary> {
        if (!directory.isResolvable || userIds.isEmpty()) return emptyMap()
        return directory
            .get()
            .findSummariesByIds(userIds)
            .mapValues { (_, user) ->
                ModuleUserSummary(id = user.id, name = user.name, email = user.email, enabled = user.enabled)
            }
    }
}

/** Validates catalog i18n keys against the single centralized dictionary. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class SharedFeatureI18nKeyDirectory(
    private val i18nService: I18nService,
) : FeatureI18nKeyDirectory {
    override fun hasKey(key: String): Boolean = i18nService.hasKey(key)
}

/** Prevents deleting i18n keys currently referenced by any group or feature and reports exact usages. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class ModuleI18nUsageChecker(
    private val groups: FeatureGroupRepository,
    private val features: FeatureDefinitionRepository,
) : I18nUsageChecker {
    override fun isKeyInUse(key: String): Boolean = findUsages(key).isNotEmpty()

    override fun findUsages(key: String): List<I18nUsageReference> = findAllUsages()[key].orEmpty()

    override fun findAllUsages(): Map<String, List<I18nUsageReference>> {
        val usages = LinkedHashMap<String, MutableList<I18nUsageReference>>()

        fun record(
            key: String?,
            type: String,
            id: String,
            field: String,
        ) {
            if (key != null) usages.getOrPut(key) { mutableListOf() }.add(I18nUsageReference(type, id, field))
        }
        groups.findAll().forEach { group ->
            record(group.titleKey, "FEATURE_GROUP", group.id, "titleKey")
            record(group.descriptionKey, "FEATURE_GROUP", group.id, "descriptionKey")
        }
        features.findAll().forEach { feature ->
            record(feature.titleKey, "FEATURE", feature.id, "titleKey")
            record(feature.descriptionKey, "FEATURE", feature.id, "descriptionKey")
            record(feature.homeActionLabelKey, "FEATURE", feature.id, "homeActionLabelKey")
        }
        return usages
    }
}

/** Exposes catalog counts to `GET /admin/system/overview` without coupling `shared` to `modules`. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class DefaultSystemCatalogStatsProvider(
    private val groups: FeatureGroupRepository,
    private val features: FeatureDefinitionRepository,
) : SystemCatalogStatsProvider {
    override fun read(): SystemCatalogStats {
        val active = features.countByEnabled(true)
        val inactive = features.countByEnabled(false)
        return SystemCatalogStats(
            featureGroups = groups.countAll(),
            features =
                SystemFeatureCounts(
                    total = active + inactive,
                    active = active,
                    inactive = inactive,
                ),
        )
    }
}
