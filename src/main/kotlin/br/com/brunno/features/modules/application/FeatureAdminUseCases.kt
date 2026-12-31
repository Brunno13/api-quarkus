package br.com.brunno.features.modules.application

import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupNotFoundException
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureNotFoundException
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.features.modules.domain.HomeWidgetNotFoundException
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

data class EnrichedFeatureGroup(
    val group: FeatureGroup,
    val featureCount: Long,
)

data class EnrichedFeatureDefinition(
    val definition: FeatureDefinition,
    val restrictedUsersCount: Long,
    val summariesCount: Long,
)

data class UserPermissionDetailView(
    val featureId: String,
    val grantedAt: String,
    val grantedBy: String,
    val grantedByName: String?,
)

data class UserPermissionsView(
    val userId: UUID,
    val featureIds: List<String>,
    val permissions: List<UserPermissionDetailView>,
)

data class FeatureUserPermissionRow(
    val userId: UUID,
    val userName: String?,
    val userEmail: String?,
    val enabled: Boolean?,
    val grantedAt: String,
    val grantedBy: String,
    val grantedByName: String?,
)

data class EnrichedFeatureSummary(
    val summary: StoredFeatureSummary,
    val userName: String?,
    val userEmail: String?,
)

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class FeatureCatalogQueryUseCase(
    private val groups: FeatureGroupRepository,
    private val features: FeatureDefinitionRepository,
    private val permissions: UserFeaturePermissionRepository,
    private val summaries: FeatureSummaryRepository,
) {
    fun listGroupsWithCounts(): List<EnrichedFeatureGroup> {
        val countsByGroup = features.findAll().groupingBy { it.groupId }.eachCount()
        return groups
            .findAll()
            .sortedWith(compareBy({ it.order }, { it.id }))
            .map { group ->
                EnrichedFeatureGroup(group = group, featureCount = (countsByGroup[group.id] ?: 0).toLong())
            }
    }

    fun countFeaturesInGroup(groupId: String): Long = features.countByGroupId(groupId)

    fun listFeaturesWithCounts(): List<EnrichedFeatureDefinition> {
        val all =
            features
                .findAll()
                .sortedWith(compareBy({ it.groupId }, { it.order }, { it.id }))
        if (all.isEmpty()) return emptyList()
        val permCounts = permissions.countGroupedByFeatureId()
        val summaryCounts = summaries.countGroupedByFeatureId()
        return all.map { definition ->
            EnrichedFeatureDefinition(
                definition = definition,
                restrictedUsersCount = permCounts[definition.id] ?: 0L,
                summariesCount = summaryCounts[definition.id] ?: 0L,
            )
        }
    }

    fun getFeatureWithCounts(featureId: String): EnrichedFeatureDefinition {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        return enrichFeature(features.findById(slug) ?: throw FeatureNotFoundException())
    }

    fun enrichFeature(definition: FeatureDefinition): EnrichedFeatureDefinition =
        EnrichedFeatureDefinition(
            definition = definition,
            restrictedUsersCount = permissions.countByFeatureId(definition.id),
            summariesCount = summaries.countByFeatureId(definition.id),
        )
}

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

    fun listPermissionsDetailed(userId: UUID): UserPermissionsView {
        val stored = permissions.findByUser(userId).sortedBy { it.featureId }
        val ids = stored.map { it.featureId }
        val granters = users.findSummariesByIds(stored.map { it.grantedBy }.toSet())
        val details =
            stored.map { perm ->
                UserPermissionDetailView(
                    featureId = perm.featureId,
                    grantedAt = perm.grantedAt.toString(),
                    grantedBy = perm.grantedBy.toString(),
                    grantedByName = granters[perm.grantedBy]?.name,
                )
            }
        return UserPermissionsView(userId = userId, featureIds = ids, permissions = details)
    }

    fun listFeatureUsers(
        featureId: String,
        search: String?,
    ): List<FeatureUserPermissionRow> {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        val term = sanitizeFeatureSearch(search)
        if (features.findById(slug) == null) {
            throw FeatureNotFoundException()
        }
        val stored = permissions.findByFeatureId(slug)
        val userIds = stored.flatMap { listOf(it.userId, it.grantedBy) }.toSet()
        val summariesById = users.findSummariesByIds(userIds)
        return stored
            .map { perm ->
                val target = summariesById[perm.userId]
                val granter = summariesById[perm.grantedBy]
                FeatureUserPermissionRow(
                    userId = perm.userId,
                    userName = target?.name,
                    userEmail = target?.email,
                    enabled = target?.enabled,
                    grantedAt = perm.grantedAt.toString(),
                    grantedBy = perm.grantedBy.toString(),
                    grantedByName = granter?.name,
                )
            }.filter { row ->
                term == null ||
                    row.userName?.lowercase()?.contains(term) == true ||
                    row.userEmail?.lowercase()?.contains(term) == true
            }.sortedWith(compareBy({ it.userEmail.orEmpty() }, { it.userId.toString() }))
    }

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

    fun getFallbackSummary(
        featureId: String,
        userId: UUID,
    ): EnrichedFeatureSummary {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        if (features.findById(slug) == null) {
            throw FeatureNotFoundException()
        }
        val stored = summaries.findByUserAndFeature(userId, slug) ?: throw HomeWidgetNotFoundException()
        val user = users.findSummariesByIds(setOf(userId))[userId]
        return EnrichedFeatureSummary(stored, user?.name, user?.email)
    }

    fun listFallbackSummariesPage(
        featureId: String,
        page: Int,
        size: Int,
    ): Pair<List<EnrichedFeatureSummary>, Long> {
        val slug = FeatureValidation.requireSlug(featureId, "featureId")
        if (features.findById(slug) == null) {
            throw FeatureNotFoundException()
        }
        val (items, total) = summaries.findPageByFeatureId(slug, page, size)
        val userMap = users.findSummariesByIds(items.map { it.userId }.toSet())
        return items.map { stored ->
            val user = userMap[stored.userId]
            EnrichedFeatureSummary(stored, user?.name, user?.email)
        } to total
    }

    fun saveFallbackSummary(
        featureId: String,
        userId: UUID,
        command: FallbackSummaryCommand,
    ): EnrichedFeatureSummary {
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
        val user = users.findSummariesByIds(setOf(userId))[userId]
        return EnrichedFeatureSummary(saved, user?.name, user?.email)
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

private const val MAX_FEATURE_SEARCH_LENGTH = 100

private fun sanitizeFeatureSearch(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.length > MAX_FEATURE_SEARCH_LENGTH || trimmed.any(Char::isISOControl)) {
        throw InvalidModuleDataException("Invalid search query")
    }
    return trimmed.lowercase()
}
