package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel

/**
 * Validated runtime configuration for the conservative Web SPA auth channel (AQK-31).
 * Kept free of framework types so both `application` and `api` layers stay decoupled
 * from configuration loaders.
 */
class WebAuthPolicy(
    val enabled: Boolean,
    val allowedOrigins: Set<String>,
    val cookieSecure: Boolean,
    val cookiePath: String,
    val accessTokenTtlSeconds: Long,
    val sessionPolicy: SessionPolicy,
    val maxRotations: Int,
    val maxActiveSessions: Int,
) {
    val cookieName: String
        get() = if (cookieSecure) SECURE_COOKIE_NAME else INSECURE_COOKIE_NAME

    fun toChannelConfig(): AuthChannelConfig =
        AuthChannelConfig(
            channel = AuthSessionChannel.WEB,
            sessionPolicy = sessionPolicy,
            accessTokenTtlSeconds = accessTokenTtlSeconds,
            maxRotations = maxRotations,
            maxActiveSessions = maxActiveSessions,
        )

    init {
        require(cookiePath.length in 1..MAX_COOKIE_PATH_LENGTH && COOKIE_PATH_REGEX.matches(cookiePath)) {
            "Web auth cookie path must be an absolute path ending in /auth/web"
        }
        require(accessTokenTtlSeconds in MIN_ACCESS_TOKEN_TTL_SECONDS..MAX_ACCESS_TOKEN_TTL_SECONDS) {
            "Web auth access token TTL must be between $MIN_ACCESS_TOKEN_TTL_SECONDS and " +
                "$MAX_ACCESS_TOKEN_TTL_SECONDS seconds"
        }
        require(sessionPolicy.absoluteTtlSeconds <= MAX_ABSOLUTE_TTL_SECONDS) {
            "Web auth absolute session TTL must not exceed $MAX_ABSOLUTE_TTL_SECONDS seconds"
        }
        require(sessionPolicy.idleTtlSeconds <= MAX_IDLE_TTL_SECONDS) {
            "Web auth idle session TTL must not exceed $MAX_IDLE_TTL_SECONDS seconds"
        }
        require(maxRotations in 1..AuthSession.MAX_ROTATIONS) {
            "Web auth max rotations must be between 1 and ${AuthSession.MAX_ROTATIONS}"
        }
        require(maxActiveSessions in 1..MAX_ACTIVE_SESSIONS_LIMIT) {
            "Web auth max active sessions must be between 1 and $MAX_ACTIVE_SESSIONS_LIMIT"
        }
        if (enabled) {
            require(allowedOrigins.isNotEmpty()) {
                "Web auth requires at least one allowed origin when enabled"
            }
        }
    }

    override fun toString(): String =
        "WebAuthPolicy(enabled=$enabled, origins=${allowedOrigins.size}, cookieSecure=$cookieSecure, " +
            "cookiePath=$cookiePath, accessTtl=$accessTokenTtlSeconds, " +
            "idleTtl=${sessionPolicy.idleTtlSeconds}, absoluteTtl=${sessionPolicy.absoluteTtlSeconds}, " +
            "maxRotations=$maxRotations, maxActiveSessions=$maxActiveSessions)"

    companion object {
        const val SECURE_COOKIE_NAME = "__Secure-aqk_refresh"
        const val INSECURE_COOKIE_NAME = "aqk_refresh"
        const val DEFAULT_COOKIE_PATH = "/auth/web"
        const val DEFAULT_ACCESS_TOKEN_TTL_SECONDS = 300L
        const val DEFAULT_IDLE_TTL_SECONDS = 1_800L
        const val DEFAULT_ABSOLUTE_TTL_SECONDS = 28_800L
        const val DEFAULT_MAX_ROTATIONS = 500
        const val DEFAULT_MAX_ACTIVE_SESSIONS = 3

        const val MIN_ACCESS_TOKEN_TTL_SECONDS = 60L
        const val MAX_ACCESS_TOKEN_TTL_SECONDS = 900L
        const val MAX_IDLE_TTL_SECONDS = 86_400L
        const val MAX_ABSOLUTE_TTL_SECONDS = 604_800L
        const val MAX_ACTIVE_SESSIONS_LIMIT = 20
        const val MAX_COOKIE_PATH_LENGTH = 128

        private val COOKIE_PATH_REGEX = Regex("^(/auth/web|(/[a-zA-Z0-9_-]+)+/auth/web)$")

        val DEFAULT =
            WebAuthPolicy(
                enabled = false,
                allowedOrigins = emptySet(),
                cookieSecure = true,
                cookiePath = DEFAULT_COOKIE_PATH,
                accessTokenTtlSeconds = DEFAULT_ACCESS_TOKEN_TTL_SECONDS,
                sessionPolicy = SessionPolicy(DEFAULT_ABSOLUTE_TTL_SECONDS, DEFAULT_IDLE_TTL_SECONDS),
                maxRotations = DEFAULT_MAX_ROTATIONS,
                maxActiveSessions = DEFAULT_MAX_ACTIVE_SESSIONS,
            )
    }
}
