package br.com.brunno.shared.persistence

import com.mongodb.client.MongoDatabase

/** Result of executing one idempotent MongoDB schema migration. */
enum class MigrationOutcome {
    APPLIED,
    ALREADY_APPLIED,
}

/**
 * Controlled, fail-closed migration error. Messages must identify the migration
 * and structural cause (collection, index or validation rule) without ever
 * including connection URIs, credentials, password hashes or user data.
 */
class SchemaMigrationException(
    val migrationId: String,
    val reason: String,
    cause: Throwable? = null,
) : RuntimeException("MongoDB migration $migrationId failed: $reason", cause)

/** Contract for a versioned, idempotent MongoDB schema migration. */
interface MongoSchemaMigration {
    val id: String

    fun execute(database: MongoDatabase): MigrationOutcome
}
