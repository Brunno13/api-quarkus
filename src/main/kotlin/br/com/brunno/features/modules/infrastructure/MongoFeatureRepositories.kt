package br.com.brunno.features.modules.infrastructure

import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import br.com.brunno.features.modules.domain.UserFeaturePermissionRepository
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Provider
import org.bson.Document
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class MongoFeatureGroupRepository(
    private val mongoClientProvider: Provider<MongoClient>,
    @ConfigProperty(name = "quarkus.mongodb.database") private val databaseName: String,
) : FeatureGroupRepository {
    private val collection: MongoCollection<Document> by lazy {
        MongoFeatureCatalogSupport.collection(
            mongoClientProvider.get(),
            databaseName,
            MongoFeatureCatalogSupport.GROUPS_COLLECTION,
        )
    }

    override fun findAll(): List<FeatureGroup> =
        MongoFeatureCatalogSupport.safeMapDocuments(
            collection.find(),
            MongoFeatureCatalogSupport.GROUPS_COLLECTION,
            log,
            ::toDomain,
        )

    override fun findById(id: String): FeatureGroup? = collection.find(Filters.eq("_id", id)).first()?.let(::toDomain)

    override fun save(group: FeatureGroup): FeatureGroup {
        val doc =
            Document("_id", group.id)
                .append("title", group.title)
                .append("description", group.description)
                .append("order", group.order)
                .append("enabled", group.enabled)
        collection.replaceOne(Filters.eq("_id", group.id), doc, ReplaceOptions().upsert(true))
        return group
    }

    override fun deleteById(id: String): Boolean = collection.deleteOne(Filters.eq("_id", id)).deletedCount == 1L

    private fun toDomain(doc: Document): FeatureGroup =
        FeatureGroup(
            id = doc.getString("_id"),
            title = doc.getString("title"),
            description = doc.getString("description"),
            order = (doc["order"] as Number).toInt(),
            enabled = doc.getBoolean("enabled", true),
        )

    private companion object {
        val log: Logger = Logger.getLogger(MongoFeatureGroupRepository::class.java)
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class MongoFeatureDefinitionRepository(
    private val mongoClientProvider: Provider<MongoClient>,
    @ConfigProperty(name = "quarkus.mongodb.database") private val databaseName: String,
) : FeatureDefinitionRepository {
    private val collection: MongoCollection<Document> by lazy {
        MongoFeatureCatalogSupport.collection(
            mongoClientProvider.get(),
            databaseName,
            MongoFeatureCatalogSupport.FEATURES_COLLECTION,
        )
    }

    override fun findAll(): List<FeatureDefinition> =
        MongoFeatureCatalogSupport.safeMapDocuments(
            collection.find(),
            MongoFeatureCatalogSupport.FEATURES_COLLECTION,
            log,
            ::toDomain,
        )

    override fun findById(id: String): FeatureDefinition? =
        collection
            .find(Filters.eq("_id", id))
            .first()
            ?.let(::toDomain)

    override fun countByGroupId(groupId: String): Long =
        collection.countDocuments(
            Filters.eq("groupId", groupId),
        )

    override fun save(definition: FeatureDefinition): FeatureDefinition {
        val doc =
            Document("_id", definition.id)
                .append("groupId", definition.groupId)
                .append("title", definition.title)
                .append("description", definition.description)
                .append("icon", definition.icon)
                .append("order", definition.order)
                .append("enabled", definition.enabled)
                .append("minAppVersion", definition.minAppVersion)
                .append("showOnHome", definition.showOnHome)
                .append("homeOrder", definition.homeOrder)
                .append("homeActionLabel", definition.homeActionLabel)
                .append("accessMode", definition.accessMode.name)
                .append("allowedRoles", definition.allowedRoles.sorted())
                .append("config", MongoFeatureCatalogSupport.toDocument(definition.config))
        collection.replaceOne(Filters.eq("_id", definition.id), doc, ReplaceOptions().upsert(true))
        return definition
    }

    override fun deleteById(id: String): Boolean = collection.deleteOne(Filters.eq("_id", id)).deletedCount == 1L

    private fun toDomain(doc: Document): FeatureDefinition =
        FeatureDefinition(
            id = doc.getString("_id"),
            groupId = doc.getString("groupId"),
            title = doc.getString("title"),
            description = doc.getString("description"),
            icon = doc.getString("icon"),
            order = (doc["order"] as Number).toInt(),
            enabled = doc.getBoolean("enabled", true),
            minAppVersion = doc.getString("minAppVersion") ?: "1.0.0",
            showOnHome = doc.getBoolean("showOnHome", false),
            homeOrder = (doc["homeOrder"] as? Number)?.toInt(),
            homeActionLabel = doc.getString("homeActionLabel"),
            accessMode =
                FeatureAccessMode.valueOf(
                    doc.getString("accessMode") ?: FeatureAccessMode.ALL_AUTHENTICATED.name,
                ),
            allowedRoles = doc.getList("allowedRoles", String::class.java)?.toSet().orEmpty(),
            config = MongoFeatureCatalogSupport.fromDocument(doc.get("config", Document::class.java)),
        )

    private companion object {
        val log: Logger = Logger.getLogger(MongoFeatureDefinitionRepository::class.java)
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class MongoUserFeaturePermissionRepository(
    private val mongoClientProvider: Provider<MongoClient>,
    @ConfigProperty(name = "quarkus.mongodb.database") private val databaseName: String,
) : UserFeaturePermissionRepository {
    private val collection: MongoCollection<Document> by lazy {
        MongoFeatureCatalogSupport.collection(
            mongoClientProvider.get(),
            databaseName,
            MongoFeatureCatalogSupport.PERMISSIONS_COLLECTION,
        )
    }

    override fun findFeatureIdsByUser(userId: UUID): Set<String> =
        collection
            .find(Filters.eq("userId", userId.toString()))
            .map { it.getString("featureId") }
            .toSet()

    override fun hasPermission(
        userId: UUID,
        featureId: String,
    ): Boolean = collection.countDocuments(MongoFeatureCatalogSupport.userFeatureFilter(userId, featureId)) > 0L

    override fun grant(permission: UserFeaturePermission): UserFeaturePermission {
        val docId = "${permission.userId}:${permission.featureId}"
        val doc =
            Document("_id", docId)
                .append("userId", permission.userId.toString())
                .append("featureId", permission.featureId)
                .append("grantedAt", MongoFeatureCatalogSupport.toDate(permission.grantedAt))
                .append("grantedBy", permission.grantedBy.toString())
        collection.replaceOne(Filters.eq("_id", docId), doc, ReplaceOptions().upsert(true))
        return permission
    }

    override fun revoke(
        userId: UUID,
        featureId: String,
    ): Boolean = MongoFeatureCatalogSupport.deleteUserFeature(collection, userId, featureId)

    override fun deleteByFeatureId(featureId: String) {
        collection.deleteMany(Filters.eq("featureId", featureId))
    }
}

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class MongoFeatureSummaryRepository(
    private val mongoClientProvider: Provider<MongoClient>,
    @ConfigProperty(name = "quarkus.mongodb.database") private val databaseName: String,
) : FeatureSummaryRepository {
    private val collection: MongoCollection<Document> by lazy {
        MongoFeatureCatalogSupport.collection(
            mongoClientProvider.get(),
            databaseName,
            MongoFeatureCatalogSupport.SUMMARIES_COLLECTION,
        )
    }

    override fun findByUserAndFeature(
        userId: UUID,
        featureId: String,
    ): StoredFeatureSummary? =
        collection
            .find(MongoFeatureCatalogSupport.userFeatureFilter(userId, featureId))
            .first()
            ?.let(::toDomain)

    override fun findByUser(userId: UUID): Map<String, StoredFeatureSummary> =
        MongoFeatureCatalogSupport
            .safeMapDocuments(
                collection.find(Filters.eq("userId", userId.toString())),
                MongoFeatureCatalogSupport.SUMMARIES_COLLECTION,
                log,
                ::toDomain,
            ).associateBy { it.featureId }

    override fun save(summary: StoredFeatureSummary): StoredFeatureSummary {
        val docId = "${summary.userId}:${summary.featureId}"
        val doc =
            Document("_id", docId)
                .append("userId", summary.userId.toString())
                .append("featureId", summary.featureId)
                .append("schemaVersion", summary.schemaVersion)
                .append("badgeCount", summary.badgeCount)
                .append("badgeTone", summary.badgeTone)
                .append("updatedAt", MongoFeatureCatalogSupport.toDate(summary.updatedAt))
                .append("summary", MongoFeatureCatalogSupport.toDocument(summary.summary))
        collection.replaceOne(Filters.eq("_id", docId), doc, ReplaceOptions().upsert(true))
        return summary
    }

    override fun delete(
        userId: UUID,
        featureId: String,
    ): Boolean = MongoFeatureCatalogSupport.deleteUserFeature(collection, userId, featureId)

    override fun deleteByFeatureId(featureId: String) {
        collection.deleteMany(Filters.eq("featureId", featureId))
    }

    private fun toDomain(doc: Document): StoredFeatureSummary =
        StoredFeatureSummary(
            userId = UUID.fromString(doc.getString("userId")),
            featureId = doc.getString("featureId"),
            schemaVersion = (doc["schemaVersion"] as Number).toInt(),
            badgeCount = (doc["badgeCount"] as? Number)?.toInt(),
            badgeTone = doc.getString("badgeTone"),
            updatedAt = MongoFeatureCatalogSupport.toInstant(doc, "updatedAt"),
            summary = MongoFeatureCatalogSupport.fromDocument(doc.get("summary", Document::class.java)),
        )

    private companion object {
        val log: Logger = Logger.getLogger(MongoFeatureSummaryRepository::class.java)
    }
}
