package br.com.brunno.features.modules.domain

import java.util.UUID

interface FeatureGroupRepository {
    fun findAll(): List<FeatureGroup>

    fun findById(id: String): FeatureGroup?

    fun save(group: FeatureGroup): FeatureGroup

    fun deleteById(id: String): Boolean
}

interface FeatureDefinitionRepository {
    fun findAll(): List<FeatureDefinition>

    fun findById(id: String): FeatureDefinition?

    fun countByGroupId(groupId: String): Long

    fun save(definition: FeatureDefinition): FeatureDefinition

    fun deleteById(id: String): Boolean
}

interface UserFeaturePermissionRepository {
    fun findFeatureIdsByUser(userId: UUID): Set<String>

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

    fun save(summary: StoredFeatureSummary): StoredFeatureSummary

    fun delete(
        userId: UUID,
        featureId: String,
    ): Boolean

    fun deleteByFeatureId(featureId: String)
}
