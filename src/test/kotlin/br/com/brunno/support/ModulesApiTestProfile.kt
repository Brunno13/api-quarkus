package br.com.brunno.support

import br.com.brunno.features.modules.application.FeatureSummarySource
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import br.com.brunno.features.modules.domain.UserFeaturePermissionRepository
import br.com.brunno.shared.features.RequiresFeature
import io.quarkus.security.Authenticated
import io.quarkus.test.junit.QuarkusTestProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ModulesApiTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
            "app.storage.s3.enabled" to "false",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestProfileUserRepository::class.java,
            InMemoryAvatarStorage::class.java,
            InMemoryFeatureGroupRepository::class.java,
            InMemoryFeatureDefinitionRepository::class.java,
            InMemoryUserFeaturePermissionRepository::class.java,
            InMemoryFeatureSummaryRepository::class.java,
            InMemoryFeatureSummarySource::class.java,
        )
}

/** Test-only endpoint protected by `@RequiresFeature` to exercise the centralized filter over HTTP. */
@Path("/test-features/reports")
@Authenticated
@RequiresFeature("reports")
@Produces(MediaType.APPLICATION_JSON)
class TestGuardedFeatureResource {
    @GET
    fun status(): Map<String, String> = mapOf("status" to "ok")

    @GET
    @Path("/export")
    @RequiresFeature("reports-export")
    fun export(): Map<String, String> = mapOf("export" to "ok")
}

@Alternative
@ApplicationScoped
class InMemoryFeatureGroupRepository : FeatureGroupRepository {
    private val items = ConcurrentHashMap<String, FeatureGroup>()

    fun reset() = items.clear()

    override fun findAll(): List<FeatureGroup> = items.values.toList()

    override fun findById(id: String): FeatureGroup? = items[id]

    override fun save(group: FeatureGroup): FeatureGroup = group.also { items[it.id] = it }

    override fun deleteById(id: String): Boolean = items.remove(id) != null
}

@Alternative
@ApplicationScoped
class InMemoryFeatureDefinitionRepository : FeatureDefinitionRepository {
    private val items = ConcurrentHashMap<String, FeatureDefinition>()

    @Volatile
    var failOnRead: Boolean = false

    fun reset() {
        failOnRead = false
        items.clear()
    }

    override fun findAll(): List<FeatureDefinition> {
        if (failOnRead) error("simulated persistence outage")
        return items.values.toList()
    }

    override fun findById(id: String): FeatureDefinition? {
        if (failOnRead) error("simulated persistence outage")
        return items[id]
    }

    override fun countByGroupId(groupId: String): Long =
        items.values
            .count { it.groupId == groupId }
            .toLong()

    override fun save(definition: FeatureDefinition): FeatureDefinition = definition.also { items[it.id] = it }

    override fun deleteById(id: String): Boolean = items.remove(id) != null
}

@Alternative
@ApplicationScoped
class InMemoryUserFeaturePermissionRepository : UserFeaturePermissionRepository {
    private val items = ConcurrentHashMap.newKeySet<Pair<UUID, String>>()

    fun reset() = items.clear()

    override fun findFeatureIdsByUser(userId: UUID): Set<String> =
        items
            .filter { it.first == userId }
            .map { it.second }
            .toSet()

    override fun hasPermission(
        userId: UUID,
        featureId: String,
    ): Boolean = (userId to featureId) in items

    override fun grant(permission: UserFeaturePermission): UserFeaturePermission {
        items += permission.userId to permission.featureId
        return permission
    }

    override fun revoke(
        userId: UUID,
        featureId: String,
    ): Boolean = items.remove(userId to featureId)

    override fun deleteByFeatureId(featureId: String) {
        items.removeIf { it.second == featureId }
    }
}

@Alternative
@ApplicationScoped
class InMemoryFeatureSummaryRepository : FeatureSummaryRepository {
    private val items = ConcurrentHashMap<Pair<UUID, String>, StoredFeatureSummary>()

    fun reset() = items.clear()

    override fun findByUserAndFeature(
        userId: UUID,
        featureId: String,
    ): StoredFeatureSummary? = items[userId to featureId]

    override fun findByUser(userId: UUID): Map<String, StoredFeatureSummary> =
        items
            .filterKeys { it.first == userId }
            .mapKeys { it.key.second }

    override fun save(summary: StoredFeatureSummary): StoredFeatureSummary {
        items[summary.userId to summary.featureId] = summary
        return summary
    }

    override fun delete(
        userId: UUID,
        featureId: String,
    ): Boolean = items.remove(userId to featureId) != null

    override fun deleteByFeatureId(featureId: String) {
        items.keys.removeIf { it.second == featureId }
    }
}

@Alternative
@ApplicationScoped
class InMemoryFeatureSummarySource : FeatureSummarySource {
    private val live = ConcurrentHashMap<String, FeatureSummarySource.LiveSummary>()
    private val failing = ConcurrentHashMap.newKeySet<String>()

    fun reset() {
        live.clear()
        failing.clear()
    }

    fun failFor(featureId: String) {
        failing += featureId
    }

    fun putLive(
        featureId: String,
        snapshot: FeatureSummarySource.LiveSummary,
    ) {
        live[featureId] = snapshot
    }

    override fun hasProvider(featureId: String): Boolean = live.containsKey(featureId) || featureId in failing

    override fun badgeFor(
        featureId: String,
        userId: UUID,
    ): Pair<Int?, String?> {
        if (featureId in failing) throw IllegalStateException("provider error")
        val snap = live[featureId]
        return snap?.badgeCount to snap?.badgeTone
    }

    override fun summarizeFor(
        featureId: String,
        userId: UUID,
    ): FeatureSummarySource.LiveSummary? {
        if (featureId in failing) throw IllegalStateException("provider error")
        return live[featureId]
    }
}
