package br.com.brunno.shared.http

import io.quarkus.runtime.Startup
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.time.Clock

/** Fixed-window quota expressed in whole seconds. */
data class HttpRateLimitQuota(
    val maxRequests: Int,
    val windowSeconds: Int,
) {
    init {
        require(maxRequests > 0) { "HTTP rate limit maxRequests must be positive" }
        require(windowSeconds in MIN_WINDOW_SECONDS..MAX_WINDOW_SECONDS) {
            "HTTP rate limit windowSeconds must be between $MIN_WINDOW_SECONDS and $MAX_WINDOW_SECONDS"
        }
    }

    companion object {
        const val MIN_WINDOW_SECONDS = 1
        const val MAX_WINDOW_SECONDS = 86_400
    }
}

/** Validated configuration for the global default HTTP rate limiter (AQK-29). */
data class GlobalHttpRateLimitSettings(
    val enabled: Boolean,
    val readPerUser: HttpRateLimitQuota,
    val readPerIp: HttpRateLimitQuota,
    val writePerUser: HttpRateLimitQuota,
    val writePerIp: HttpRateLimitQuota,
    val maxBuckets: Int,
) {
    init {
        require(maxBuckets in MIN_BUCKETS..MAX_BUCKETS) {
            "app.http.rate-limit.max-buckets must be between $MIN_BUCKETS and $MAX_BUCKETS"
        }
    }

    companion object {
        const val MIN_BUCKETS = 100
        const val MAX_BUCKETS = 200_000
        const val DEFAULT_MAX_BUCKETS = 10_000
        const val DEFAULT_READ_USER_MAX = 120
        const val DEFAULT_READ_IP_MAX = 300
        const val DEFAULT_WRITE_USER_MAX = 40
        const val DEFAULT_WRITE_IP_MAX = 100
        const val DEFAULT_WINDOW_SECONDS = 60
    }
}

/**
 * Startup-validated holder owning the single process-wide
 * [InMemoryHttpRateLimiter]. Fails startup immediately (fail closed) on any
 * invalid quota or bucket-limit configuration.
 */
@Startup
@Singleton
class GlobalHttpRateLimitRuntime(
    @ConfigProperty(name = "app.http.rate-limit.enabled", defaultValue = "false")
    enabled: Boolean,
    @ConfigProperty(
        name = "app.http.rate-limit.read.user.max-requests",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_READ_USER_MAX}",
    )
    readUserMax: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.read.user.window-seconds",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WINDOW_SECONDS}",
    )
    readUserWindow: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.read.ip.max-requests",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_READ_IP_MAX}",
    )
    readIpMax: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.read.ip.window-seconds",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WINDOW_SECONDS}",
    )
    readIpWindow: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.write.user.max-requests",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WRITE_USER_MAX}",
    )
    writeUserMax: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.write.user.window-seconds",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WINDOW_SECONDS}",
    )
    writeUserWindow: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.write.ip.max-requests",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WRITE_IP_MAX}",
    )
    writeIpMax: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.write.ip.window-seconds",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_WINDOW_SECONDS}",
    )
    writeIpWindow: Int,
    @ConfigProperty(
        name = "app.http.rate-limit.max-buckets",
        defaultValue = "${GlobalHttpRateLimitSettings.DEFAULT_MAX_BUCKETS}",
    )
    maxBuckets: Int,
) {
    val settings: GlobalHttpRateLimitSettings =
        GlobalHttpRateLimitSettings(
            enabled = enabled,
            readPerUser = HttpRateLimitQuota(readUserMax, readUserWindow),
            readPerIp = HttpRateLimitQuota(readIpMax, readIpWindow),
            writePerUser = HttpRateLimitQuota(writeUserMax, writeUserWindow),
            writePerIp = HttpRateLimitQuota(writeIpMax, writeIpWindow),
            maxBuckets = maxBuckets,
        )

    val limiter: InMemoryHttpRateLimiter =
        InMemoryHttpRateLimiter(
            maxBuckets = settings.maxBuckets,
            clock = Clock.systemUTC(),
        )
}
