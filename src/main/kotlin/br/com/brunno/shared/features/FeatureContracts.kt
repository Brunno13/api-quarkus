package br.com.brunno.shared.features

import jakarta.ws.rs.NameBinding
import java.lang.annotation.Inherited
import java.time.Instant
import java.util.UUID

/**
 * Declares that a JAX-RS resource class or method belongs to the specified
 * feature ID and must pass centralized feature-enabled and access checks.
 *
 * The value must be a feature slug (`^[a-z0-9][a-z0-9_-]{0,63}$`). Business
 * feature resources must carry it at class level (enforced by ArchUnit
 * `ARCH007`). Invalid values and missing evaluators fail closed with HTTP 500.
 */
@Inherited
@NameBinding
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresFeature(
    val value: String,
)

enum class FeatureAccessDecision {
    ALLOWED,
    DISABLED,
    ACCESS_DENIED,
}

/**
 * Transversal evaluator consumed by the `@RequiresFeature` JAX-RS filter so
 * future features inherit centralized access checks without importing
 * `features.modules` internals.
 */
interface FeatureAccessEvaluator {
    fun evaluate(
        featureId: String,
        userId: UUID,
        roles: Set<String>,
    ): FeatureAccessDecision
}

/**
 * Snapshot produced by a feature module for the standardized Home widget
 * envelope (`GET /app/home` and `GET /app/home/{featureId}`).
 */
data class FeatureSummarySnapshot(
    val schemaVersion: Int,
    val badgeCount: Int? = null,
    val badgeTone: String? = null,
    val updatedAt: Instant,
    val summary: Map<String, Any?>,
)

/** Minimal user identity summary exposed across feature boundaries without importing `users`. */
data class FeatureUserSummary(
    val id: UUID,
    val name: String,
    val email: String,
    val enabled: Boolean,
)

/**
 * Transversal user directory used by feature ADMIN operations to reject
 * permissions or summaries for unknown users and enrich displays without importing `users`.
 */
fun interface FeatureUserDirectory {
    fun exists(userId: UUID): Boolean

    fun findSummariesByIds(userIds: Set<UUID>): Map<UUID, FeatureUserSummary> = emptyMap()

    fun findNamesByIds(userIds: Set<UUID>): Map<UUID, String> = findSummariesByIds(userIds).mapValues { it.value.name }
}

/**
 * CDI plug-in contract implemented by feature modules that provide live menu
 * badges and/or standardized Home summary widgets.
 *
 * Providers run outside the HTTP request thread with a bounded timeout, so they
 * must rely only on the given `userId` (no request-scoped beans). `summary`
 * may contain only JSON primitives, maps and lists; invalid snapshots degrade
 * the widget to `UNAVAILABLE`.
 */
interface FeatureSummaryProvider {
    val featureId: String

    fun badgeCountFor(userId: UUID): Int? = null

    fun badgeToneFor(userId: UUID): String? = null

    fun summarizeFor(userId: UUID): FeatureSummarySnapshot?

    /** Locale-aware variant resolved at the HTTP edge (defaults to [summarizeFor]). */
    fun summarizeFor(
        userId: UUID,
        locale: String,
    ): FeatureSummarySnapshot? = summarizeFor(userId)
}
