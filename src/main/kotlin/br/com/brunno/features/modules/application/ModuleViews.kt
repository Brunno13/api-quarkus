package br.com.brunno.features.modules.application

import java.time.Instant
import java.util.UUID

/**
 * Application-level port decoupling `features.modules.application` from
 * `shared.features` (preserving ARCH003 inward-only boundaries).
 */
interface FeatureSummarySource {
    data class LiveSummary(
        val schemaVersion: Int,
        val badgeCount: Int? = null,
        val badgeTone: String? = null,
        val updatedAt: Instant,
        val summary: Map<String, Any?>,
    )

    fun badgeFor(
        featureId: String,
        userId: UUID,
    ): Pair<Int?, String?>

    fun summarizeFor(
        featureId: String,
        userId: UUID,
    ): LiveSummary?

    fun summarizeFor(
        featureId: String,
        userId: UUID,
        locale: String,
    ): LiveSummary? = summarizeFor(featureId, userId)

    fun hasProvider(featureId: String): Boolean
}

/** Minimal user summary consumed by `modules.application` without importing `shared` (`ARCH003`). */
data class ModuleUserSummary(
    val id: UUID,
    val name: String,
    val email: String,
    val enabled: Boolean,
)

/** Application port used by ADMIN operations to reject grants for unknown users. */
fun interface FeatureUserLookup {
    fun exists(userId: UUID): Boolean

    fun findSummariesByIds(userIds: Set<UUID>): Map<UUID, ModuleUserSummary> = emptyMap()
}

/** Application port validating that referenced catalog i18n keys exist. */
fun interface FeatureI18nKeyDirectory {
    fun hasKey(key: String): Boolean
}

data class MenuItemView(
    val featureId: String,
    val titleKey: String,
    val descriptionKey: String,
    val icon: String,
    val order: Int,
    val minAppVersion: String,
    val badgeCount: Int? = null,
    val badgeTone: String? = null,
)

data class MenuGroupView(
    val id: String,
    val titleKey: String,
    val descriptionKey: String?,
    val order: Int,
    val items: List<MenuItemView>,
)

data class AppMenuView(
    val generatedAt: Instant,
    val groups: List<MenuGroupView>,
)

enum class HomeWidgetStatus {
    OK,
    UNAVAILABLE,
}

data class HomeWidgetView(
    val featureId: String,
    val titleKey: String,
    val icon: String,
    val actionLabelKey: String?,
    val order: Int,
    val minAppVersion: String,
    val status: HomeWidgetStatus,
    val schemaVersion: Int?,
    val badgeCount: Int?,
    val badgeTone: String?,
    val updatedAt: Instant?,
    val summary: Map<String, Any?>?,
)

data class AppHomeView(
    val generatedAt: Instant,
    val widgets: List<HomeWidgetView>,
)
