package br.com.brunno.shared.persistence

import com.mongodb.client.MongoClient
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.runtime.Startup
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
import jakarta.inject.Provider
import jakarta.interceptor.Interceptor
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger

/**
 * Applies pending MongoDB schema migrations automatically on startup when
 * `app.db.migrations.auto-apply=true` (enabled by default in `prod`, disabled
 * in `dev`/`test`) and the HTTP server is enabled (skipped in CLI mode).
 * Runs after static security/key startup checks (`APPLICATION + 100`) and
 * fails closed so Swarm rolls back if a migration fails.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class MongoSchemaMigrationStartup
    @Inject
    constructor(
        private val mongoClientProvider: Provider<MongoClient>,
        @ConfigProperty(name = "quarkus.mongodb.database")
        private val databaseName: String,
        @ConfigProperty(name = "app.db.migrations.auto-apply", defaultValue = "false")
        private val autoApply: Boolean,
        @ConfigProperty(name = "quarkus.http.host-enabled", defaultValue = "true")
        private val httpHostEnabled: Boolean = true,
    ) {
        @Startup(STARTUP_PRIORITY)
        fun runOnStartup() {
            if (!autoApply) {
                log.info("MongoDB automatic startup migrations are disabled")
                return
            }
            if (!httpHostEnabled) {
                log.info("MongoDB automatic startup migrations skipped because HTTP server is disabled")
                return
            }
            require(databaseName.isNotBlank()) { "MongoDB database name is required for migrations" }
            MongoSchemaMigrationRunner().run(mongoClientProvider.get().getDatabase(databaseName))
        }

        private companion object {
            const val STARTUP_PRIORITY = Interceptor.Priority.APPLICATION + 100
            val log: Logger = Logger.getLogger(MongoSchemaMigrationStartup::class.java)
        }
    }
