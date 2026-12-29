package br.com.brunno.features.modules.infrastructure

import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import br.com.brunno.shared.persistence.MongoSchemaMigrations
import com.mongodb.client.MongoClients
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * Real-MongoDB integration tests for AQK-28 catalog, permissions and fallback
 * summaries. Runs only under mongoIntegrationTest with disposable databases.
 */
@Tag("mongodb-integration")
class MongoFeatureCatalogIntegrationTest {
    private val now = Instant.parse("2026-12-27T18:00:00.000Z")

    @Test
    fun `persists groups and features and counts by groupId`() =
        withDatabase { client, name ->
            val groupRepo = MongoFeatureGroupRepository({ client }, name)
            val featureRepo = MongoFeatureDefinitionRepository({ client }, name)

            groupRepo.save(FeatureGroup("daily", "group.daily.title", "group.daily.desc", order = 1, enabled = true))
            val saved =
                featureRepo.save(
                    FeatureDefinition(
                        id = "tasks",
                        groupId = "daily",
                        titleKey = "feature.tasks.title",
                        descriptionKey = "feature.tasks.desc",
                        icon = "tasks",
                        order = 1,
                        enabled = true,
                        minAppVersion = "1.2.0",
                        showOnHome = true,
                        homeOrder = 1,
                        homeActionLabelKey = "feature.tasks.action",
                        accessMode = FeatureAccessMode.RESTRICTED,
                        allowedRoles = setOf("ADMIN"),
                        config = mapOf("maxItems" to 20),
                    ),
                )

            assertEquals("group.daily.title", groupRepo.findById("daily")?.titleKey)
            val loaded = featureRepo.findById(saved.id)
            assertNotNull(loaded)
            assertEquals("1.2.0", loaded?.minAppVersion)
            assertEquals(FeatureAccessMode.RESTRICTED, loaded?.accessMode)
            assertEquals(1L, featureRepo.countByGroupId("daily"))
            assertTrue(featureRepo.deleteById("tasks"))
            assertEquals(0L, featureRepo.countByGroupId("daily"))
            assertTrue(groupRepo.deleteById("daily"))
            assertNull(groupRepo.findById("daily"))
        }

    @Test
    fun `grants lists revokes and deletes user permissions in real time`() =
        withDatabase { client, name ->
            val permRepo = MongoUserFeaturePermissionRepository({ client }, name)
            val userId = UUID.randomUUID()
            val adminId = UUID.randomUUID()

            assertFalse(permRepo.hasPermission(userId, "reports"))
            permRepo.grant(UserFeaturePermission(userId, "reports", now, adminId))
            permRepo.grant(UserFeaturePermission(userId, "documents", now, adminId))
            assertTrue(permRepo.hasPermission(userId, "reports"))
            assertEquals(setOf("reports", "documents"), permRepo.findFeatureIdsByUser(userId))
            assertTrue(permRepo.revoke(userId, "reports"))
            assertFalse(permRepo.hasPermission(userId, "reports"))
            permRepo.deleteByFeatureId("documents")
            assertTrue(permRepo.findFeatureIdsByUser(userId).isEmpty())
        }

    @Test
    fun `persists updates queries and deletes fallback summaries`() =
        withDatabase { client, name ->
            val summaryRepo = MongoFeatureSummaryRepository({ client }, name)
            val userId = UUID.randomUUID()

            summaryRepo.save(
                StoredFeatureSummary(
                    userId = userId,
                    featureId = "reports",
                    schemaVersion = 1,
                    badgeCount = 2,
                    badgeTone = "primary",
                    updatedAt = now,
                    summary = mapOf("value" to 75, "delta" to "+6%"),
                ),
            )
            val loaded = summaryRepo.findByUserAndFeature(userId, "reports")
            assertNotNull(loaded)
            assertEquals(2, loaded?.badgeCount)
            assertEquals(75, (loaded?.summary?.get("value") as Number).toInt())
            assertEquals(1, summaryRepo.findByUser(userId).size)

            assertTrue(summaryRepo.delete(userId, "reports"))
            assertNull(summaryRepo.findByUserAndFeature(userId, "reports"))
        }

    private fun withDatabase(block: (com.mongodb.client.MongoClient, String) -> Unit) {
        val uri =
            System.getenv("MONGODB_URI")?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("MONGODB_URI is required for MongoDB integration tests")
        val baseDb =
            System.getenv("MONGODB_DATABASE")?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("MONGODB_DATABASE is required for MongoDB integration tests")
        require(baseDb.startsWith("api_quarkus_it_")) { "MONGODB_DATABASE must start with api_quarkus_it_" }
        val dbName = "${baseDb}_${UUID.randomUUID().toString().replace("-", "").take(8)}"

        MongoClients.create(uri).use { client ->
            val db = client.getDatabase(dbName)
            try {
                for (migration in MongoSchemaMigrations.all()) {
                    migration.execute(db)
                }
                block(client, dbName)
            } finally {
                db.drop()
            }
        }
    }
}
