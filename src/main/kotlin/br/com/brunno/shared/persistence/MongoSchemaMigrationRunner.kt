package br.com.brunno.shared.persistence

import com.mongodb.MongoException
import com.mongodb.client.MongoDatabase
import org.jboss.logging.Logger

/**
 * Executes versioned MongoDB schema migrations in order under an exclusive
 * distributed lock. Fails closed on any validation, conflict or connectivity
 * error with structured diagnostic logs free of credentials or user data.
 */
class MongoSchemaMigrationRunner(
    private val migrations: List<MongoSchemaMigration> = MongoSchemaMigrations.all(),
    private val lock: MongoSchemaMigrationLock = MongoSchemaMigrationLock(),
) {
    @Suppress("SwallowedException")
    fun run(database: MongoDatabase): Map<String, MigrationOutcome> {
        log.infof(
            "Starting MongoDB schema migrations (database=%s, migrations=%d)",
            database.name,
            migrations.size,
        )
        return try {
            lock.withLock(database) {
                val results = linkedMapOf<String, MigrationOutcome>()
                for (migration in migrations) {
                    results[migration.id] = runSingle(database, migration)
                }
                log.infof(
                    "MongoDB schema migrations completed (database=%s, applied=%d, verified=%d)",
                    database.name,
                    results.values.count { it == MigrationOutcome.APPLIED },
                    results.values.count { it == MigrationOutcome.ALREADY_APPLIED },
                )
                results
            }
        } catch (error: SchemaMigrationException) {
            log.errorf("MongoDB migration %s FAILED (reason=%s)", error.migrationId, error.reason)
            throw error
        } catch (error: MongoException) {
            val wrapped =
                SchemaMigrationException(
                    "lock",
                    "MongoDB error during migration (code=${error.code}, type=${error.javaClass.simpleName})",
                )
            log.errorf("MongoDB migration %s FAILED (reason=%s)", wrapped.migrationId, wrapped.reason)
            throw wrapped
        }
    }

    @Suppress("SwallowedException")
    private fun runSingle(
        database: MongoDatabase,
        migration: MongoSchemaMigration,
    ): MigrationOutcome =
        try {
            val outcome = migration.execute(database)
            log.infof("MongoDB migration %s: %s", migration.id, outcome.name)
            outcome
        } catch (error: SchemaMigrationException) {
            throw error
        } catch (error: MongoException) {
            throw SchemaMigrationException(
                migration.id,
                "MongoDB error during migration (code=${error.code}, type=${error.javaClass.simpleName})",
            )
        }

    private companion object {
        val log: Logger = Logger.getLogger(MongoSchemaMigrationRunner::class.java)
    }
}
