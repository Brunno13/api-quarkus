package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.SessionPolicy
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.shared.http.HttpSecurityPolicy
import io.quarkus.runtime.LaunchMode
import io.quarkus.runtime.Startup
import jakarta.enterprise.context.Dependent
import jakarta.enterprise.inject.Produces
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.Config

internal data class RawWebAuthSettings(
    val enabled: Boolean = false,
    val rawOrigins: String = "",
    val cookieSecure: Boolean = true,
    val cookiePath: String = WebAuthPolicy.DEFAULT_COOKIE_PATH,
    val accessTokenTtlSeconds: Long = WebAuthPolicy.DEFAULT_ACCESS_TOKEN_TTL_SECONDS,
    val idleTtlSeconds: Long = WebAuthPolicy.DEFAULT_IDLE_TTL_SECONDS,
    val absoluteTtlSeconds: Long = WebAuthPolicy.DEFAULT_ABSOLUTE_TTL_SECONDS,
    val maxRotations: Int = WebAuthPolicy.DEFAULT_MAX_ROTATIONS,
    val maxActiveSessions: Int = WebAuthPolicy.DEFAULT_MAX_ACTIVE_SESSIONS,
)

/**
 * Loads and validates `app.auth.web.*` fail-closed at startup (AQK-31).
 *
 * Disabled by default so mobile-only forks keep zero web-cookie attack surface.
 * When enabled, exact allowed origins are mandatory (HTTPS in production) and
 * insecure cookies are rejected in production.
 */
@Dependent
class WebAuthSettingsProducer {
    @Produces
    @Singleton
    @Startup
    fun webAuthPolicy(config: Config): WebAuthPolicy = parse(config, LaunchMode.current() == LaunchMode.NORMAL)

    internal companion object {
        const val ENABLED_PROPERTY = "app.auth.web.enabled"
        const val ALLOWED_ORIGINS_PROPERTY = "app.auth.web.allowed-origins"
        const val COOKIE_SECURE_PROPERTY = "app.auth.web.cookie-secure"
        const val COOKIE_PATH_PROPERTY = "app.auth.web.cookie-path"
        const val ACCESS_TOKEN_TTL_PROPERTY = "app.auth.web.access-token-ttl-seconds"
        const val IDLE_TTL_PROPERTY = "app.auth.web.session.idle-ttl-seconds"
        const val ABSOLUTE_TTL_PROPERTY = "app.auth.web.session.absolute-ttl-seconds"
        const val MAX_ROTATIONS_PROPERTY = "app.auth.web.session.max-rotations"
        const val MAX_ACTIVE_SESSIONS_PROPERTY = "app.auth.web.session.max-active-sessions"

        fun parse(
            config: Config,
            production: Boolean,
        ): WebAuthPolicy {
            val raw =
                RawWebAuthSettings(
                    enabled = config.getOptionalValue(ENABLED_PROPERTY, Boolean::class.java).orElse(false),
                    rawOrigins = config.getOptionalValue(ALLOWED_ORIGINS_PROPERTY, String::class.java).orElse(""),
                    cookieSecure = config.getOptionalValue(COOKIE_SECURE_PROPERTY, Boolean::class.java).orElse(true),
                    cookiePath =
                        config
                            .getOptionalValue(COOKIE_PATH_PROPERTY, String::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_COOKIE_PATH),
                    accessTokenTtlSeconds =
                        config
                            .getOptionalValue(ACCESS_TOKEN_TTL_PROPERTY, Long::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_ACCESS_TOKEN_TTL_SECONDS),
                    idleTtlSeconds =
                        config
                            .getOptionalValue(IDLE_TTL_PROPERTY, Long::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_IDLE_TTL_SECONDS),
                    absoluteTtlSeconds =
                        config
                            .getOptionalValue(ABSOLUTE_TTL_PROPERTY, Long::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_ABSOLUTE_TTL_SECONDS),
                    maxRotations =
                        config
                            .getOptionalValue(MAX_ROTATIONS_PROPERTY, Int::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_MAX_ROTATIONS),
                    maxActiveSessions =
                        config
                            .getOptionalValue(MAX_ACTIVE_SESSIONS_PROPERTY, Int::class.java)
                            .orElse(WebAuthPolicy.DEFAULT_MAX_ACTIVE_SESSIONS),
                )
            return validate(raw, production)
        }

        internal fun validate(
            raw: RawWebAuthSettings,
            production: Boolean,
        ): WebAuthPolicy {
            require(!production || raw.cookieSecure) {
                "Web auth refresh cookie must be Secure in production"
            }
            val origins = parseAllowedOrigins(raw.rawOrigins, production)
            return WebAuthPolicy(
                enabled = raw.enabled,
                allowedOrigins = origins,
                cookieSecure = raw.cookieSecure,
                cookiePath = raw.cookiePath,
                accessTokenTtlSeconds = raw.accessTokenTtlSeconds,
                sessionPolicy = SessionPolicy(raw.absoluteTtlSeconds, raw.idleTtlSeconds),
                maxRotations = raw.maxRotations,
                maxActiveSessions = raw.maxActiveSessions,
            )
        }

        private fun parseAllowedOrigins(
            raw: String,
            production: Boolean,
        ): Set<String> {
            if (raw.isBlank()) return emptySet()
            return raw
                .split(',')
                .map { entry ->
                    val trimmed = entry.trim()
                    require(trimmed.isNotEmpty()) { "Web auth allowed origins must not contain empty entries" }
                    HttpSecurityPolicy.validateOrigin(trimmed, production)
                    trimmed
                }.toSet()
        }
    }
}
