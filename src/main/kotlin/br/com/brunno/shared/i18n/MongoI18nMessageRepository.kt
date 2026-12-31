package br.com.brunno.shared.i18n

import com.mongodb.MongoWriteException
import com.mongodb.WriteConcern
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Provider
import org.bson.Document
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger
import java.time.Instant
import java.util.Date

/** MongoDB adapter for the centralized `i18n_messages` dictionary (V006). */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class MongoI18nMessageRepository(
    private val mongoClientProvider: Provider<MongoClient>,
    @ConfigProperty(name = "quarkus.mongodb.database") private val databaseName: String,
) : I18nMessageRepository {
    private val collection: MongoCollection<Document> by lazy {
        mongoClientProvider
            .get()
            .getDatabase(databaseName)
            .getCollection(COLLECTION_NAME)
            .withWriteConcern(WriteConcern.JOURNALED)
    }

    override fun findAll(): List<I18nEntry> =
        collection
            .find()
            .mapNotNull { doc ->
                runCatching { toDomain(doc) }
                    .onFailure { failure ->
                        log.errorf(
                            "Skipping invalid i18n_messages document (exception=%s)",
                            failure.javaClass.simpleName,
                        )
                    }.getOrNull()
            }.toList()

    override fun countAll(): Long = collection.countDocuments()

    override fun findByKey(key: String): I18nEntry? =
        collection
            .find(Filters.eq("_id", key))
            .first()
            ?.let(::toDomain)

    override fun save(entry: I18nEntry): I18nEntry {
        val translationsDoc = Document()
        for ((locale, text) in entry.translations) {
            translationsDoc[locale] = text
        }
        val doc =
            Document("_id", entry.key)
                .append("translations", translationsDoc)
                .append("system", entry.system)
                .append("updatedAt", Date.from(entry.updatedAt))
                .append("updatedBy", entry.updatedBy)
        collection.replaceOne(Filters.eq("_id", entry.key), doc, ReplaceOptions().upsert(true))
        return entry
    }

    override fun seedMissing(
        entries: List<I18nEntry>,
        now: Instant,
    ): Int {
        var changed = 0
        val nowDate = Date.from(now)
        for (entry in entries) {
            if (seedOne(entry, nowDate)) {
                changed += 1
            }
        }
        return changed
    }

    private fun seedOne(
        entry: I18nEntry,
        nowDate: Date,
    ): Boolean {
        val translationsDoc = Document()
        for ((locale, text) in entry.translations) {
            translationsDoc[locale] = text
        }
        val inserted =
            try {
                collection
                    .updateOne(
                        Filters.eq("_id", entry.key),
                        Updates.combine(
                            Updates.setOnInsert("_id", entry.key),
                            Updates.setOnInsert("translations", translationsDoc),
                            Updates.setOnInsert("system", entry.system),
                            Updates.setOnInsert("updatedAt", nowDate),
                            Updates.setOnInsert("updatedBy", I18nSettings.SYSTEM_SEED_ACTOR),
                        ),
                        UpdateOptions().upsert(true),
                    ).upsertedId != null
            } catch (failure: MongoWriteException) {
                if (failure.error.code == DUPLICATE_KEY_ERROR_CODE) false else throw failure
            }
        if (inserted) return true

        var modified = false
        for ((locale, text) in entry.translations) {
            val result =
                collection.updateOne(
                    Filters.and(Filters.eq("_id", entry.key), Filters.exists("translations.$locale", false)),
                    Updates.combine(
                        Updates.set("translations.$locale", text),
                        Updates.set("updatedAt", nowDate),
                        Updates.set("updatedBy", I18nSettings.SYSTEM_SEED_ACTOR),
                    ),
                )
            if (result.modifiedCount > 0L) modified = true
        }
        if (entry.system) {
            val result =
                collection.updateOne(
                    Filters.and(Filters.eq("_id", entry.key), Filters.ne("system", true)),
                    Updates.combine(
                        Updates.set("system", true),
                        Updates.set("updatedAt", nowDate),
                        Updates.set("updatedBy", I18nSettings.SYSTEM_SEED_ACTOR),
                    ),
                )
            if (result.modifiedCount > 0L) modified = true
        }
        return modified
    }

    override fun deleteByKey(key: String): Boolean = collection.deleteOne(Filters.eq("_id", key)).deletedCount == 1L

    private fun toDomain(doc: Document): I18nEntry {
        val translationsDoc =
            doc.get("translations", Document::class.java)
                ?: throw InvalidI18nDataException("Missing translations document")
        val translations = LinkedHashMap<String, String>(translationsDoc.size)
        for ((rawLocale, value) in translationsDoc) {
            val locale = I18nValidation.normalizeLocale(rawLocale)
            val text = (value as? String)?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            if (locale != null && text != null) {
                translations.putIfAbsent(locale, text)
            }
        }
        return I18nEntry(
            key = I18nValidation.requireKey(doc.getString("_id")),
            translations = translations,
            system = doc.getBoolean("system", false),
            updatedAt = doc.getDate("updatedAt")?.toInstant() ?: error("Missing updatedAt"),
            updatedBy = doc.getString("updatedBy") ?: I18nSettings.SYSTEM_SEED_ACTOR,
        )
    }

    companion object {
        const val COLLECTION_NAME = "i18n_messages"
        private const val DUPLICATE_KEY_ERROR_CODE = 11_000
        private val log: Logger = Logger.getLogger(MongoI18nMessageRepository::class.java)
    }
}
