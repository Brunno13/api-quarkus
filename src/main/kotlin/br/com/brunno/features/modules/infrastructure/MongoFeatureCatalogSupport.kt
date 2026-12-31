package br.com.brunno.features.modules.infrastructure

import com.mongodb.WriteConcern
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Accumulators
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Filters
import org.bson.Document
import org.bson.conversions.Bson
import org.jboss.logging.Logger
import java.time.Instant
import java.util.Date
import java.util.UUID

internal object MongoFeatureCatalogSupport {
    const val GROUPS_COLLECTION = "feature_groups"
    const val FEATURES_COLLECTION = "features"
    const val PERMISSIONS_COLLECTION = "user_feature_permissions"
    const val SUMMARIES_COLLECTION = "feature_summaries"

    fun userFeatureFilter(
        userId: UUID,
        featureId: String,
    ): Bson =
        Filters.and(
            Filters.eq("userId", userId.toString()),
            Filters.eq("featureId", featureId),
        )

    fun deleteUserFeature(
        collection: MongoCollection<Document>,
        userId: UUID,
        featureId: String,
    ): Boolean = collection.deleteOne(userFeatureFilter(userId, featureId)).deletedCount == 1L

    fun collection(
        client: MongoClient,
        databaseName: String,
        name: String,
    ): MongoCollection<Document> =
        client
            .getDatabase(databaseName)
            .getCollection(name)
            .withWriteConcern(WriteConcern.JOURNALED)

    fun toDocument(map: Map<String, Any?>): Document {
        val doc = Document()
        for ((key, value) in map) {
            doc[key] = toBsonValue(value)
        }
        return doc
    }

    private fun toBsonValue(value: Any?): Any? =
        when (value) {
            is Map<*, *> -> {
                val nested = Document()
                for ((k, v) in value) {
                    if (k is String) nested[k] = toBsonValue(v)
                }
                nested
            }

            is List<*> -> {
                value.map(::toBsonValue)
            }

            else -> {
                value
            }
        }

    fun fromDocument(doc: Document?): Map<String, Any?> {
        if (doc == null) return emptyMap()
        val result = LinkedHashMap<String, Any?>(doc.size)
        for ((key, value) in doc) {
            result[key] = fromBsonValue(value)
        }
        return result
    }

    private fun fromBsonValue(value: Any?): Any? =
        when (value) {
            is Document -> fromDocument(value)
            is List<*> -> value.map(::fromBsonValue)
            else -> value
        }

    fun toDate(instant: Instant): Date = Date.from(instant)

    fun toInstant(
        doc: Document,
        field: String,
    ): Instant =
        doc.getDate(field)?.toInstant()
            ?: error("Missing date field $field")

    fun countGroupedByFeatureId(collection: MongoCollection<Document>): Map<String, Long> {
        val counts = LinkedHashMap<String, Long>()
        collection
            .aggregate(listOf(Aggregates.group("\$featureId", Accumulators.sum("count", 1L))))
            .forEach { doc ->
                val key = doc["_id"] as? String
                val total = (doc["count"] as? Number)?.toLong() ?: 0L
                if (key != null) counts[key] = total
            }
        return counts
    }

    fun <T> safeMapDocuments(
        documents: Iterable<Document>,
        collectionName: String,
        logger: Logger,
        mapper: (Document) -> T,
    ): List<T> =
        documents.mapNotNull { doc ->
            runCatching { mapper(doc) }
                .onFailure { failure ->
                    logger.errorf(
                        "Skipping invalid %s document (exception=%s)",
                        collectionName,
                        failure.javaClass.simpleName,
                    )
                }.getOrNull()
        }
}
