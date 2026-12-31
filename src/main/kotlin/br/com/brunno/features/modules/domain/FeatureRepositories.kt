package br.com.brunno.features.modules.domain

import java.util.UUID

interface FeatureGroupRepository {
    fun findAll(): List<FeatureGroup>

    fun findById(id: String): FeatureGroup?

    fun countAll(): Long = findAll().size.toLong()

    fun save(group: FeatureGroup): FeatureGroup

    fun deleteById(id: String): Boolean
}

interface FeatureDefinitionRepository {
    fun findAll(): List<FeatureDefinition>

    fun findById(id: String): FeatureDefinition?

    fun countByGroupId(groupId: String): Long

    fun countAll(): Long = findAll().size.toLong()

    fun countByEnabled(enabled: Boolean): Long = findAll().count { it.enabled == enabled }.toLong()

    fun save(definition: FeatureDefinition): FeatureDefinition

    fun deleteById(id: String): Boolean
}

interface UserFeaturePermissionRepository {
    fun findFeatureIdsByUser(userId: UUID): Set<String>

    fun findByUser(userId: UUID): List<UserFeaturePermission> = emptyList()

    fun findByFeatureId(featureId: String): List<UserFeaturePermission> = emptyList()

    fun countByFeatureId(featureId: String): Long = findByFeatureId(featureId).size.toLong()

    fun countGroupedByFeatureId(): Map<String, Long> = emptyMap()

    fun hasPermission(
        userId: UUID,
        featureId: String,
    ): Boolean

    fun grant(permission: UserFeaturePermission): UserFeaturePermission

    fun revoke(
        userId: UUID,
        featureId: String,
    ): Boolean

    fun deleteByFeatureId(featureId: String)
}

interface FeatureSummaryRepository {
    fun findByUserAndFeature(
        userId: UUID,
        featureId: String,
    ): StoredFeatureSummary?

    fun findByUser(userId: UUID): Map<String, StoredFeatureSummary>

    fun findPageByFeatureId(
        featureId: String,
        page: Int,
        size: Int,
    ): Pair<List<StoredFeatureSummary>, Long> = emptyList<StoredFeatureSummary>() to 0L

    fun countByFeatureId(featureId: String): Long = 0L

    fun countGroupedByFeatureId(): Map<String, Long> = emptyMap()

    fun save(summary: StoredFeatureSummary): StoredFeatureSummary

    fun delete(
        userId: UUID,
        featureId: String,
    ): Boolean

    fun deleteByFeatureId(featureId: String)
}
