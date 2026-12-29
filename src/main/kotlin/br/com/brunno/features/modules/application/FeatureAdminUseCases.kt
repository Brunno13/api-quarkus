package br.com.brunno.features.modules.application

import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupNotFoundException
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureNotFoundException
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.features.modules.domain.ModuleConflictException
import br.com.brunno.features.modules.domain.ModuleUserNotFoundException
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import br.com.brunno.features.modules.domain.UserFeaturePermissionRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Clock
import java.util.UUID

/** Fallback summary payload written by ADMIN for one user and feature. */
data class FallbackSummaryCommand(
    val schemaVersion: Int,
    val badgeCount: Int?,
    val badgeTone: String?,
    val summary: Map<String, Any?>,
)

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class ManageFeatureCatalogUseCase(
    private val groups: FeatureGroupRepository,
    private val features: FeatureDefinitionRepository,
    private val permissions: UserFeaturePermissionRepository,
    private val summaries: FeatureSummaryRepository,
    private val i18nKeys: FeatureI18nKeyDirectory,
) {
    fun listGroups(): List<FeatureGroup> = groups.findAll().sortedWith(compareBy({ it.order }, { it.id }))

    /**
     * Validates that every referenced translation key exists in `i18n_messages`
     * before persisting. `ADMIN`-only concurrent deletion of an unused key falls
     * back safely on read without leaking internal keys or rolling back existing
     * catalog records.
     */
    fun saveGroup(group: FeatureGroup): FeatureGroup {
        requireExistingKey(group.titleKey, "titleKey")
        group.descriptionKey?.let { requireExistingKey(it, "descriptionKey") }
        return groups.save(group)
    }

    /**
     * Rejects non-empty groups. A feature saved concurrently into a group being
     * deleted stays inactive (fail closed) because its group no longer exists.
     */
    fun deleteGroup(groupId: String) {
        val slug = FeatureValidation.requireSlug(groupId, "groupId")
        if (features.countByGroupId(slug) > 0L) {
            throw ModuleConflictException("Feature group still contains features")
        }
        if (!groups.deleteById(slug)) {
            throw FeatureGroupNotFoundException()
        }
    }

    fun listFeatures(): List<FeatureDefinition> =
        features.findAll().sortedWith(
            compareBy({ it.groupId }, { it.order }, { it.id }),
        )

    fun getFeature(featureId: String): FeatureDefinition {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        return features.findById(slug) ?: throw FeatureNotFoundException()
    }

    fun saveFeature(definition: FeatureDefinition): FeatureDefinition {
        if (groups.findById(definition.groupId) == null) {
            throw FeatureGroupNotFoundException()
        }
        requireExistingKey(definition.titleKey, "titleKey")
        requireExistingKey(definition.descriptionKey, "descriptionKey")
        definition.homeActionLabelKey?.let { requireExistingKey(it, "homeActionLabelKey") }
        return features.save(definition)
    }

    private fun requireExistingKey(
        key: String,
        field: String,
    ) {
        if (!i18nKeys.hasKey(key)) {
            throw InvalidModuleDataException("Unknown $field translation key")
        }
    }

    /**
     * Removes dependent permissions and fallback summaries before the feature
     * itself, so a partial failure can be retried and stale grants can never
     * be reactivated by recreating a feature with the same ID.
     */
    fun deleteFeature(featureId: String) {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        permissions.deleteByFeatureId(slug)
        summaries.deleteByFeatureId(slug)
        val deleted = features.deleteById(slug)
        permissions.deleteByFeatureId(slug)
        summaries.deleteByFeatureId(slug)
        if (!deleted) {
            throw FeatureNotFoundException()
        }
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class ManageFeatureAccessUseCase(
    private val features: FeatureDefinitionRepository,
    private val permissions: UserFeaturePermissionRepository,
    private val summaries: FeatureSummaryRepository,
    private val users: FeatureUserLookup,
    private val clock: Clock,
) {
    fun listPermissions(userId: UUID): Set<String> = permissions.findFeatureIdsByUser(userId).sorted().toSet()

    fun grant(
        userId: UUID,
        featureId: String,
        grantedBy: UUID,
    ): UserFeaturePermission {
        val slug = requireExistingTarget(userId, featureId)
        val granted =
            permissions.grant(
                UserFeaturePermission(
                    userId = userId,
                    featureId = slug,
                    grantedAt = clock.instant(),
                    grantedBy = grantedBy,
                ),
            )
        if (features.findById(slug) == null) {
            permissions.revoke(userId, slug)
            throw FeatureNotFoundException()
        }
        return granted
    }

    fun revoke(
        userId: UUID,
        featureId: String,
    ) {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        permissions.revoke(userId, slug)
    }

    fun saveFallbackSummary(
        featureId: String,
        userId: UUID,
        command: FallbackSummaryCommand,
    ): StoredFeatureSummary {
        val slug = requireExistingTarget(userId, featureId)
        val live =
            FeatureSummarySource
                .LiveSummary(
                    schemaVersion = command.schemaVersion,
                    badgeCount = command.badgeCount,
                    badgeTone = command.badgeTone,
                    updatedAt = clock.instant(),
                    summary = command.summary,
                ).validated()
        val saved =
            summaries.save(
                StoredFeatureSummary(
                    userId = userId,
                    featureId = slug,
                    schemaVersion = live.schemaVersion,
                    badgeCount = live.badgeCount,
                    badgeTone = live.badgeTone,
                    updatedAt = live.updatedAt,
                    summary = live.summary,
                ),
            )
        if (features.findById(slug) == null) {
            summaries.delete(userId, slug)
            throw FeatureNotFoundException()
        }
        return saved
    }

    fun deleteFallbackSummary(
        featureId: String,
        userId: UUID,
    ) {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        summaries.delete(userId, slug)
    }

    private fun requireExistingTarget(
        userId: UUID,
        featureId: String,
    ): String {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        if (features.findById(slug) == null) {
            throw FeatureNotFoundException()
        }
        if (!users.exists(userId)) {
            throw ModuleUserNotFoundException()
        }
        return slug
    }
}
