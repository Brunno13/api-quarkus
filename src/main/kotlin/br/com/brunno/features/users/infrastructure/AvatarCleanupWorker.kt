package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarCleanup
import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.infrastructure.MongoUserRepository.Companion.DEADLINE
import br.com.brunno.features.users.infrastructure.MongoUserRepository.Companion.PENDING
import br.com.brunno.features.users.infrastructure.MongoUserRepository.Companion.UPLOAD
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.runtime.Startup
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import org.bson.Document
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Startup
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class AvatarCleanupWorker(
    private val users: MongoUserRepository,
    private val storage: AvatarStorage,
    @ConfigProperty(name = "app.storage.s3.enabled", defaultValue = "false")
    private val enabled: Boolean,
) {
    private val executor = Executors.newSingleThreadScheduledExecutor()

    @PostConstruct
    fun start() {
        if (enabled) executor.scheduleWithFixedDelay(::retry, 1, 1, TimeUnit.MINUTES)
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
    }

    private val log = Logger.getLogger(AvatarCleanupWorker::class.java)

    fun retry(now: Date = Date()) {
        var documents = 0
        var invalid = 0
        val cleanup = AvatarCleanup(users, storage)
        try {
            val due = Filters.or(Filters.exists("$PENDING.0"), Filters.lte(DEADLINE, now))
            users
                .mongoCollection()
                .withDocumentClass(Document::class.java)
                .find(due)
                .projection(Projections.include(UPLOAD, DEADLINE, PENDING))
                .iterator()
                .use { cursor ->
                    for (user in cursor) {
                        documents++
                        if (!processSafely(user, cleanup, now)) invalid++
                    }
                }
        } catch (_: RuntimeException) {
            log.warn("Avatar cleanup scan deferred for retry")
        } finally {
            if (documents > 0) {
                log.infof(
                    "Avatar cleanup documents=%d completed=%d deferred=%d invalid=%d",
                    documents,
                    cleanup.completed,
                    cleanup.deferred,
                    invalid,
                )
            }
        }
    }

    private fun processSafely(
        user: Document,
        cleanup: AvatarCleanup,
        now: Date,
    ): Boolean =
        try {
            process(user, cleanup, now)
            true
        } catch (_: RuntimeException) {
            log.warn("Avatar cleanup skipped an inconsistent document")
            false
        }

    private fun process(
        user: Document,
        cleanup: AvatarCleanup,
        now: Date,
    ) {
        val id = UUID.fromString(user.getString("_id"))
        if (user.getDate(DEADLINE)?.after(now) == false) {
            user.getString(UPLOAD)?.let { cleanup.deleteRetired(id, it) }
        }
        user.getList(PENDING, String::class.java).orEmpty().forEach { cleanup.deleteRetired(id, it) }
    }
}
