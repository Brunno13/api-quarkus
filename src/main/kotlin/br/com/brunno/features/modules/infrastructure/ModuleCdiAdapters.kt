package br.com.brunno.features.modules.infrastructure

import br.com.brunno.features.modules.application.EvaluateFeatureAccessUseCase
import br.com.brunno.features.modules.application.FeatureSummarySource
import br.com.brunno.features.modules.application.FeatureUserLookup
import br.com.brunno.features.modules.domain.FeatureAccessOutcome
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.shared.features.FeatureAccessDecision
import br.com.brunno.shared.features.FeatureAccessEvaluator
import br.com.brunno.shared.features.FeatureSummaryProvider
import br.com.brunno.shared.features.FeatureUserDirectory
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
    ): FeatureSummarySource.LiveSummary? =
        providersByFeatureId[featureId]?.let { provider ->
            withTimeout { provider.summarizeFor(userId) }?.let { snap ->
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
}
