package br.com.brunno.features.modules.application

import br.com.brunno.features.modules.domain.FeatureAccessDeniedException
import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureAccessOutcome
import br.com.brunno.features.modules.domain.FeatureAccessPolicy
import br.com.brunno.features.modules.domain.FeatureBadgeTone
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureDisabledException
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.features.modules.domain.HomeWidgetNotFoundException
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermissionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import org.jboss.logging.Logger
import java.time.Clock
import java.util.UUID

/** Catalog view filtered for one caller: active groups and the features the caller may use. */
data class AllowedCatalog(
    val activeGroups: List<FeatureGroup>,
    val allowedFeatures: List<FeatureDefinition>,
)

/** Single access decision together with the definition it was evaluated against. */
data class ResolvedFeatureAccess(
    val definition: FeatureDefinition?,
    val outcome: FeatureAccessOutcome,
)

/**
 * Single source of truth for the effective feature state. A feature is active
 * only when it exists, is enabled and its menu group exists and is enabled.
 * Used by the `@RequiresFeature` gate, the menu and the Home endpoints.
 */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class FeatureAccessResolver(
    private val groups: FeatureGroupRepository,
    private val features: FeatureDefinitionRepository,
    private val permissions: UserFeaturePermissionRepository,
) {
    fun resolve(
        featureId: String,
        userId: UUID,
        roles: Set<String>,
    ): ResolvedFeatureAccess {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        val definition = features.findById(slug)
        val groupActive = definition != null && groups.findById(definition.groupId)?.enabled == true
        val hasPermission =
            definition != null &&
                definition.enabled &&
                groupActive &&
                definition.accessMode == FeatureAccessMode.RESTRICTED &&
                permissions.hasPermission(userId, slug)
        return ResolvedFeatureAccess(
            definition = definition,
            outcome = FeatureAccessPolicy.evaluate(definition, groupActive, roles, hasPermission),
        )
    }

    fun allowedCatalog(
        userId: UUID,
        roles: Set<String>,
    ): AllowedCatalog {
        val activeGroups =
            groups
                .findAll()
                .filter { it.enabled }
                .sortedWith(compareBy({ it.order }, { it.id }))
        val activeGroupIds = activeGroups.map { it.id }.toSet()
        val userPermissionIds = permissions.findFeatureIdsByUser(userId)
        val allowed =
            features.findAll().filter { definition ->
                FeatureAccessPolicy.evaluate(
                    definition = definition,
                    groupActive = definition.groupId in activeGroupIds,
                    userRoles = roles,
                    hasExplicitPermission = definition.id in userPermissionIds,
                ) == FeatureAccessOutcome.ALLOWED
            }
        return AllowedCatalog(activeGroups, allowed)
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class EvaluateFeatureAccessUseCase(
    private val resolver: FeatureAccessResolver,
) {
    fun evaluate(
        featureId: String,
        userId: UUID,
        roles: Set<String>,
    ): FeatureAccessOutcome = resolver.resolve(featureId, userId, roles).outcome
}

/**
 * Validates and normalizes a summary coming from a provider or from persisted
 * fallback data, so that invalid or non-JSON values degrade only that widget.
 */
internal fun FeatureSummarySource.LiveSummary.validated(): FeatureSummarySource.LiveSummary {
    val count = FeatureValidation.requireBadgeCount(badgeCount)
    val parsedTone = FeatureBadgeTone.fromWire(badgeTone)?.wireValue
    return copy(
        schemaVersion = FeatureValidation.requireSchemaVersion(schemaVersion),
        badgeCount = count,
        badgeTone = count?.let { parsedTone },
        summary = FeatureValidation.validatePayloadMap(summary, "summary"),
    )
}

private fun StoredFeatureSummary.toLiveSummary(): FeatureSummarySource.LiveSummary =
    FeatureSummarySource.LiveSummary(
        schemaVersion = schemaVersion,
        badgeCount = badgeCount,
        badgeTone = badgeTone,
        updatedAt = updatedAt,
        summary = summary,
    )

private fun badgeToneOrDefault(
    badgeCount: Int?,
    badgeTone: String?,
): String? = badgeCount?.let { badgeTone ?: FeatureBadgeTone.PRIMARY.wireValue }

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class GetAppMenuUseCase(
    private val resolver: FeatureAccessResolver,
    private val summaries: FeatureSummaryRepository,
    private val summarySource: FeatureSummarySource,
    private val clock: Clock,
) {
    fun execute(
        userId: UUID,
        roles: Set<String>,
    ): AppMenuView {
        val catalog = resolver.allowedCatalog(userId, roles)
        val fallbackSummaries = summaries.findByUser(userId)
        val featuresByGroup = catalog.allowedFeatures.groupBy { it.groupId }

        val menuGroups =
            catalog.activeGroups.mapNotNull { group ->
                val items =
                    featuresByGroup[group.id]
                        .orEmpty()
                        .sortedWith(compareBy({ it.order }, { it.id }))
                        .map { def -> toMenuItem(def, userId, fallbackSummaries[def.id]) }
                items.takeIf { it.isNotEmpty() }?.let {
                    MenuGroupView(
                        id = group.id,
                        titleKey = group.titleKey,
                        descriptionKey = group.descriptionKey,
                        order = group.order,
                        items = it,
                    )
                }
            }

        return AppMenuView(generatedAt = clock.instant(), groups = menuGroups)
    }

    private fun toMenuItem(
        definition: FeatureDefinition,
        userId: UUID,
        fallback: StoredFeatureSummary?,
    ): MenuItemView {
        val (badgeCount, badgeTone) = resolveMenuBadge(definition.id, userId, fallback)
        return MenuItemView(
            featureId = definition.id,
            titleKey = definition.titleKey,
            descriptionKey = definition.descriptionKey,
            icon = definition.icon,
            order = definition.order,
            minAppVersion = definition.minAppVersion,
            badgeCount = badgeCount,
            badgeTone = badgeTone,
        )
    }

    private fun resolveMenuBadge(
        featureId: String,
        userId: UUID,
        fallback: StoredFeatureSummary?,
    ): Pair<Int?, String?> =
        runCatching {
            val (rawCount, rawTone) =
                if (summarySource.hasProvider(featureId)) {
                    summarySource.badgeFor(featureId, userId)
                } else {
                    fallback?.badgeCount to fallback?.badgeTone
                }
            val count = FeatureValidation.requireBadgeCount(rawCount)
            count to badgeToneOrDefault(count, FeatureBadgeTone.fromWire(rawTone)?.wireValue)
        }.getOrElse { failure ->
            log.warnf(
                "Menu badge failed (featureId=%s, exception=%s)",
                featureId,
                failure.javaClass.simpleName,
            )
            null to null
        }

    private companion object {
        val log: Logger = Logger.getLogger(GetAppMenuUseCase::class.java)
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class GetAppHomeUseCase(
    private val resolver: FeatureAccessResolver,
    private val summaries: FeatureSummaryRepository,
    private val summarySource: FeatureSummarySource,
    private val clock: Clock,
) {
    /**
     * Home list: features without a provider and without persisted fallback data
     * have nothing to show and are omitted; failing widgets degrade to UNAVAILABLE.
     */
    fun executeAll(
        userId: UUID,
        roles: Set<String>,
        locale: String = "en",
    ): AppHomeView {
        val fallbackSummaries = summaries.findByUser(userId)
        val widgets =
            resolver
                .allowedCatalog(userId, roles)
                .allowedFeatures
                .filter { it.showOnHome }
                .sortedWith(compareBy({ it.homeOrder ?: Int.MAX_VALUE }, { it.order }, { it.id }))
                .mapNotNull { definition -> buildWidget(definition, userId, fallbackSummaries[definition.id], locale) }
        return AppHomeView(generatedAt = clock.instant(), widgets = widgets)
    }

    /**
     * Single widget retry: disabled features return FEATURE_DISABLED, forbidden
     * features FEATURE_ACCESS_DENIED, features not shown on Home 404, and a
     * widget without data returns status OK with a null summary.
     */
    fun executeSingle(
        featureId: String,
        userId: UUID,
        roles: Set<String>,
        locale: String = "en",
    ): HomeWidgetView {
        val definition = requireHomeWidgetDefinition(resolver.resolve(featureId, userId, roles))
        val fallback = summaries.findByUserAndFeature(userId, definition.id)
        return buildWidget(definition, userId, fallback, locale) ?: emptyWidget(definition)
    }

    private fun requireHomeWidgetDefinition(resolved: ResolvedFeatureAccess): FeatureDefinition {
        val definition = resolved.definition
        val failure =
            when {
                resolved.outcome == FeatureAccessOutcome.DISABLED || definition == null -> FeatureDisabledException()
                resolved.outcome == FeatureAccessOutcome.ACCESS_DENIED -> FeatureAccessDeniedException()
                !definition.showOnHome -> HomeWidgetNotFoundException()
                else -> null
            }
        if (failure != null) throw failure
        return requireNotNull(definition)
    }

    private fun buildWidget(
        definition: FeatureDefinition,
        userId: UUID,
        fallback: StoredFeatureSummary?,
        locale: String,
    ): HomeWidgetView? =
        runCatching {
            val resolved =
                if (summarySource.hasProvider(definition.id)) {
                    summarySource.summarizeFor(definition.id, userId, locale)
                } else {
                    fallback?.toLiveSummary()
                }
            resolved?.validated()?.let { toOkWidget(definition, it) }
        }.getOrElse { failure ->
            log.errorf(
                "Home summary failed (featureId=%s, exception=%s)",
                definition.id,
                failure.javaClass.simpleName,
            )
            baseWidget(definition, HomeWidgetStatus.UNAVAILABLE)
        }

    private fun toOkWidget(
        definition: FeatureDefinition,
        resolved: FeatureSummarySource.LiveSummary,
    ): HomeWidgetView =
        baseWidget(definition, HomeWidgetStatus.OK).copy(
            schemaVersion = resolved.schemaVersion,
            badgeCount = resolved.badgeCount,
            badgeTone = badgeToneOrDefault(resolved.badgeCount, resolved.badgeTone),
            updatedAt = resolved.updatedAt,
            summary = resolved.summary,
        )

    private fun emptyWidget(definition: FeatureDefinition): HomeWidgetView = baseWidget(definition, HomeWidgetStatus.OK)

    private fun baseWidget(
        definition: FeatureDefinition,
        status: HomeWidgetStatus,
    ): HomeWidgetView =
        HomeWidgetView(
            featureId = definition.id,
            titleKey = definition.titleKey,
            icon = definition.icon,
            actionLabelKey = definition.homeActionLabelKey,
            order = definition.homeOrder ?: definition.order,
            minAppVersion = definition.minAppVersion,
            status = status,
            schemaVersion = null,
            badgeCount = null,
            badgeTone = null,
            updatedAt = null,
            summary = null,
        )

    private companion object {
        val log: Logger = Logger.getLogger(GetAppHomeUseCase::class.java)
    }
}
