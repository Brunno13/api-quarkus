package br.com.brunno.features.users.infrastructure

import org.eclipse.microprofile.config.Config
import java.net.URI
import java.net.URISyntaxException

/**
 * Runtime view of the `app.storage.*` configuration. Credentials come only
 * from the secret file mounted through `QUARKUS_CONFIG_LOCATIONS`; the
 * remaining values come from environment variables. Nothing is hardcoded.
 */
data class S3AvatarStorageSettings(
    val enabled: Boolean,
    val endpoint: String?,
    val region: String?,
    val bucket: String?,
    val pathStyleAccess: Boolean,
    val prefix: String,
    val accessKeyId: String?,
    val secretAccessKey: String?,
) {
    override fun toString() = "S3AvatarStorageSettings(enabled=$enabled, [REDACTED])"

    companion object {
        const val DEFAULT_PREFIX = "avatars/"
        const val DEFAULT_PATH_STYLE_ACCESS = true

        fun from(config: Config): S3AvatarStorageSettings =
            S3AvatarStorageSettings(
                enabled = config.optionalBoolean(ENABLED_PROPERTY, false),
                endpoint = config.optionalString(ENDPOINT_PROPERTY)?.trimEnd('/').takeUnless { it.isNullOrBlank() },
                region = config.optionalString(REGION_PROPERTY),
                bucket = config.optionalString(BUCKET_PROPERTY),
                pathStyleAccess = config.optionalBoolean(PATH_STYLE_PROPERTY, DEFAULT_PATH_STYLE_ACCESS),
                prefix = config.optionalString(PREFIX_PROPERTY) ?: DEFAULT_PREFIX,
                accessKeyId = config.optionalString(ACCESS_KEY_ID_PROPERTY),
                secretAccessKey = config.optionalString(SECRET_ACCESS_KEY_PROPERTY),
            )

        /**
         * Fails closed when storage is enabled but incomplete. Error messages
         * never include configured values.
         */
        fun requireComplete(settings: S3AvatarStorageSettings): S3AvatarStorageSettings {
            if (!settings.enabled || isComplete(settings)) return settings
            throw IllegalStateException("Avatar storage configuration is incomplete")
        }

        private fun isComplete(settings: S3AvatarStorageSettings): Boolean =
            hasCredentials(settings) && hasEndpoint(settings) && hasPrefix(settings)

        private fun hasCredentials(settings: S3AvatarStorageSettings): Boolean =
            !settings.region.isNullOrBlank() &&
                !settings.bucket.isNullOrBlank() &&
                !settings.accessKeyId.isNullOrBlank() &&
                !settings.secretAccessKey.isNullOrBlank()

        private val SEGMENT = Regex("[a-zA-Z0-9._-]+")

        private fun hasPrefix(settings: S3AvatarStorageSettings): Boolean {
            val prefix = settings.prefix
            val segments = prefix.dropLast(1).split("/")
            return prefix.endsWith("/") && segments.all { SEGMENT.matches(it) && it != "." && it != ".." }
        }

        private fun hasEndpoint(settings: S3AvatarStorageSettings): Boolean {
            val endpoint =
                try {
                    URI(settings.endpoint.orEmpty())
                } catch (_: URISyntaxException) {
                    return false
                }
            return endpoint.scheme in setOf("http", "https") && !endpoint.host.isNullOrBlank() &&
                endpoint.userInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null &&
                endpoint.path.isNullOrEmpty() && (endpoint.port == -1 || endpoint.port in 1..MAX_PORT)
        }

        private fun Config.optionalString(name: String): String? =
            getOptionalValue(name, String::class.java)
                .filter { it.isNotBlank() }
                .orElse(null)

        private fun Config.optionalBoolean(
            name: String,
            default: Boolean,
        ): Boolean = getOptionalValue(name, Boolean::class.java).orElse(default)

        private const val MAX_PORT = 65535
        private const val ENABLED_PROPERTY = "app.storage.s3.enabled"
        private const val ENDPOINT_PROPERTY = "app.storage.s3.endpoint"
        private const val REGION_PROPERTY = "app.storage.s3.region"
        private const val BUCKET_PROPERTY = "app.storage.s3.bucket"
        private const val PATH_STYLE_PROPERTY = "app.storage.s3.path-style-access"
        private const val PREFIX_PROPERTY = "app.storage.avatars.prefix"
        private const val ACCESS_KEY_ID_PROPERTY = "app.storage.s3.access-key-id"
        private const val SECRET_ACCESS_KEY_PROPERTY = "app.storage.s3.secret-access-key"
    }
}
