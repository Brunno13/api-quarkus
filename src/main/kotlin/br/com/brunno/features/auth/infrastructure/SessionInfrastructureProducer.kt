package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.RefreshTokenGenerator
import br.com.brunno.features.auth.application.SessionPolicy
import br.com.brunno.features.auth.domain.AuthSessionRepository
import com.mongodb.client.MongoClient
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.Dependent
import jakarta.enterprise.inject.Produces
import jakarta.inject.Provider
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.time.Clock

/**
 * CDI boundary for the refresh session stack. Active only when
 * `app.auth.sessions.enabled=true`; production enables it together with
 * persisted storage. Invalid lifetime configuration fails closed here and
 * never falls back to in-memory state.
 */
@Dependent
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class SessionInfrastructureProducer {
    @Produces
    @Singleton
    fun sessionPolicy(
        @ConfigProperty(name = "app.auth.session.absolute-ttl-seconds", defaultValue = "2592000")
        absoluteTtlSeconds: Long,
        @ConfigProperty(name = "app.auth.session.idle-ttl-seconds", defaultValue = "604800")
        idleTtlSeconds: Long,
    ): SessionPolicy = SessionPolicy(absoluteTtlSeconds, idleTtlSeconds)

    @Produces
    @Singleton
    fun refreshTokenGenerator(): RefreshTokenGenerator = RandomRefreshTokenGenerator()

    @Produces
    @Singleton
    fun sessionClock(): Clock = Clock.systemUTC()

    @Produces
    @Singleton
    fun authSessionRepository(
        mongoClientProvider: Provider<MongoClient>,
        @ConfigProperty(name = "quarkus.mongodb.database") databaseName: String,
    ): AuthSessionRepository =
        MongoAuthSessionRepository(
            mongoClientProvider.get(),
            databaseName,
        )
}
