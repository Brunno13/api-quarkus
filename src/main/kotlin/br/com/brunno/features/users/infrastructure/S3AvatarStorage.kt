package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.AvatarStorageUnavailableException
import br.com.brunno.features.users.domain.StoredAvatar
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.runtime.Startup
import jakarta.annotation.PostConstruct
import jakarta.enterprise.context.ApplicationScoped
import org.eclipse.microprofile.config.Config

/**
 * [AvatarStorage] backed by a SigV4 S3 client. Configuration is read at
 * runtime (including credentials from the secret file mounted via
 * `QUARKUS_CONFIG_LOCATIONS`); enabling storage with incomplete settings
 * fails startup instead of falling back to anonymous access. When disabled,
 * every operation reports storage as unavailable.
 */
@Startup
@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class S3AvatarStorage(
    private val config: Config,
) : AvatarStorage {
    private lateinit var settings: S3AvatarStorageSettings
    private var client: GarageS3Client? = null

    @PostConstruct
    fun init() {
        settings = S3AvatarStorageSettings.requireComplete(S3AvatarStorageSettings.from(config))
        if (settings.enabled) {
            client = GarageS3Client(settings, HttpClientS3Transport())
        }
    }

    override fun requireEnabled() {
        activeClient()
    }

    override fun put(
        key: String,
        content: ByteArray,
        contentType: String,
    ) {
        requireAvatarKey(key)
        activeClient().putObject(key, content, contentType)
    }

    override fun get(key: String): StoredAvatar {
        requireAvatarKey(key)
        return activeClient().getObject(key)
    }

    override fun delete(key: String) {
        requireAvatarKey(key)
        activeClient().deleteObject(key)
    }

    private fun requireAvatarKey(key: String) {
        require(key.startsWith(settings.prefix)) { "Avatar key outside configured prefix" }
    }

    private fun activeClient(): GarageS3Client = client ?: throw AvatarStorageUnavailableException()
}
