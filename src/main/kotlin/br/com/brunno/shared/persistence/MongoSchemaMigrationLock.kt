package br.com.brunno.shared.persistence

import com.mongodb.MongoException
import com.mongodb.MongoServerException
import com.mongodb.WriteConcern
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndReplaceOptions
import com.mongodb.client.model.ReturnDocument
import org.bson.Document
import org.jboss.logging.Logger
import java.time.Clock
import java.time.Duration
import java.util.Date
import java.util.UUID

/**
 * Distributed exclusive lease lock in `schema_migrations_lock` so concurrent
 * replicas starting at the same time serialize schema migrations safely.
 */
open class MongoSchemaMigrationLock(
    private val clock: Clock = Clock.systemUTC(),
    private val leaseDuration: Duration = DEFAULT_LEASE,
    private val waitTimeout: Duration = DEFAULT_WAIT_TIMEOUT,
    private val pollIntervalMillis: Long = DEFAULT_POLL_INTERVAL_MILLIS,
) {
    open fun <T> withLock(
        database: MongoDatabase,
        block: () -> T,
    ): T {
        val ownerId = UUID.randomUUID().toString()
        acquire(database, ownerId)
        return try {
            block()
        } finally {
            release(database, ownerId)
        }
    }

    private fun acquire(
        database: MongoDatabase,
        ownerId: String,
    ) {
        val collection =
            database
                .getCollection(LOCK_COLLECTION)
                .withWriteConcern(WriteConcern.JOURNALED)
        val deadline = clock.instant().plus(waitTimeout)

        while (true) {
            if (tryAcquireOnce(collection, ownerId)) return

            if (!clock.instant().isBefore(deadline)) {
                throw SchemaMigrationException(
                    LOCK_MIGRATION_ID,
                    "timed out waiting for exclusive lock in $LOCK_COLLECTION",
                )
            }
            sleepBriefly()
        }
    }

    @Suppress("SwallowedException")
    private fun tryAcquireOnce(
        collection: com.mongodb.client.MongoCollection<Document>,
        ownerId: String,
    ): Boolean {
        val now = clock.instant()
        val candidate =
            Document("_id", LOCK_DOCUMENT_ID)
                .append("ownerId", ownerId)
                .append("acquiredAt", Date.from(now))
                .append("expiresAt", Date.from(now.plus(leaseDuration)))

        return try {
            val replaced =
                collection.findOneAndReplace(
                    Filters.and(
                        Filters.eq("_id", LOCK_DOCUMENT_ID),
                        Filters.lte("expiresAt", Date.from(now)),
                    ),
                    candidate,
                    FindOneAndReplaceOptions()
                        .upsert(true)
                        .returnDocument(ReturnDocument.AFTER),
                )
            replaced?.getString("ownerId") == ownerId
        } catch (error: MongoException) {
            if (error is MongoServerException && error.code == DUPLICATE_KEY_ERROR_CODE) {
                false
            } else {
                // Intentionally omit raw MongoException cause so startup stacktraces never leak URIs or PII.
                val type = error.javaClass.simpleName
                throw SchemaMigrationException(
                    LOCK_MIGRATION_ID,
                    "MongoDB error during lock acquisition (code=${error.code}, type=$type)",
                )
            }
        }
    }

    private fun release(
        database: MongoDatabase,
        ownerId: String,
    ) {
        runCatching {
            database
                .getCollection(LOCK_COLLECTION)
                .withWriteConcern(WriteConcern.JOURNALED)
                .deleteOne(
                    Filters.and(
                        Filters.eq("_id", LOCK_DOCUMENT_ID),
                        Filters.eq("ownerId", ownerId),
                    ),
                )
        }.onFailure {
            log.warn("Failed to release MongoDB migration lock; lease will expire automatically")
        }
    }

    private fun sleepBriefly() {
        try {
            Thread.sleep(pollIntervalMillis)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw SchemaMigrationException(
                LOCK_MIGRATION_ID,
                "interrupted while waiting for migration lock",
                interrupted,
            )
        }
    }

    companion object {
        const val LOCK_COLLECTION = "schema_migrations_lock"
        const val LOCK_DOCUMENT_ID = "schema-migrations"
        private const val LOCK_MIGRATION_ID = "lock"
        private const val DUPLICATE_KEY_ERROR_CODE = 11000
        private const val DEFAULT_POLL_INTERVAL_MILLIS = 150L
        val DEFAULT_LEASE: Duration = Duration.ofMinutes(5)
        val DEFAULT_WAIT_TIMEOUT: Duration = Duration.ofSeconds(30)
        private val log: Logger = Logger.getLogger(MongoSchemaMigrationLock::class.java)
    }
}
