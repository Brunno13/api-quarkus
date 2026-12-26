package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarChangeRateLimitPolicy
import br.com.brunno.features.users.application.AvatarChangeRateLimitQuota
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import com.mongodb.client.MongoClient
import io.quarkus.arc.profile.IfBuildProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.context.Dependent
import jakarta.enterprise.inject.Produces
import jakarta.inject.Provider
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.util.Optional

/**
 * Production-only CDI producer for avatar mutation rate limiting.
 * Not @Startup so the bootstrap CLI can run without rate-limit HMAC secrets.
 * Missing or invalid configuration fails closed when the bean is resolved.
 */
@Dependent
@IfBuildProfile("prod")
class ProductionAvatarRateLimiterProducer {
    @Produces
    @ApplicationScoped
    @Suppress("LongParameterList")
    fun avatarChangeRateLimiter(
        mongoClientProvider: Provider<MongoClient>,
        @ConfigProperty(name = "quarkus.mongodb.database") databaseName: String,
        @ConfigProperty(name = "app.users.avatar-rate-limit.hmac-key-base64")
        dedicatedSecret: Optional<String>,
        @ConfigProperty(name = "app.users.avatar-rate-limit.next-hmac-key-base64")
        dedicatedNextSecret: Optional<String>,
        @ConfigProperty(name = "app.users.avatar-rate-limit.hmac-switch-at")
        dedicatedSwitchAt: Optional<String>,
        @ConfigProperty(name = "app.auth.rate-limit.hmac-key-base64")
        fallbackSecret: Optional<String>,
        @ConfigProperty(name = "app.auth.rate-limit.next-hmac-key-base64")
        fallbackNextSecret: Optional<String>,
        @ConfigProperty(name = "app.auth.rate-limit.hmac-switch-at")
        fallbackSwitchAt: Optional<String>,
        @ConfigProperty(name = "app.users.avatar-rate-limit.user.max-attempts", defaultValue = "10")
        userMaxAttempts: Int,
        @ConfigProperty(name = "app.users.avatar-rate-limit.user.window-seconds", defaultValue = "900")
        userWindowSeconds: Long,
        @ConfigProperty(name = "app.users.avatar-rate-limit.origin.max-attempts", defaultValue = "40")
        originMaxAttempts: Int,
        @ConfigProperty(name = "app.users.avatar-rate-limit.origin.window-seconds", defaultValue = "900")
        originWindowSeconds: Long,
    ): AvatarChangeRateLimiter {
        val policy =
            AvatarChangeRateLimitPolicy(
                perUser = AvatarChangeRateLimitQuota(userMaxAttempts, userWindowSeconds),
                perOrigin = AvatarChangeRateLimitQuota(originMaxAttempts, originWindowSeconds),
            )
        val settings =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                dedicatedSecret = dedicatedSecret.orElse(null),
                dedicatedNextSecret = dedicatedNextSecret.orElse(null),
                dedicatedSwitchAt = dedicatedSwitchAt.orElse(null),
                fallbackSecret = fallbackSecret.orElse(null),
                fallbackNextSecret = fallbackNextSecret.orElse(null),
                fallbackSwitchAt = fallbackSwitchAt.orElse(null),
            )
        return MongoAvatarChangeRateLimiter(mongoClientProvider.get(), databaseName, settings)
    }
}
