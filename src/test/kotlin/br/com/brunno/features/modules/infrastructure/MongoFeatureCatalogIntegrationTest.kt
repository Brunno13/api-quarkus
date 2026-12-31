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

    @Test
    fun `supports grouped counts, feature permission listing and paginated summaries`() =
        withDatabase { client, name ->
            val groupRepo = MongoFeatureGroupRepository({ client }, name)
            val featureRepo = MongoFeatureDefinitionRepository({ client }, name)
            val permRepo = MongoUserFeaturePermissionRepository({ client }, name)
            val summaryRepo = MongoFeatureSummaryRepository({ client }, name)
            val u1 = UUID.randomUUID()
            val u2 = UUID.randomUUID()
            val adminId = UUID.randomUUID()

            groupRepo.save(FeatureGroup("ops", "group.ops.title", order = 1, enabled = true))
            featureRepo.save(
                FeatureDefinition("f1", "ops", "f.1.t", "f.1.d", "tasks", 1, true, "1.0.0"),
            )
            featureRepo.save(
                FeatureDefinition("f2", "ops", "f.2.t", "f.2.d", "chart", 2, false, "1.0.0"),
            )
            assertEquals(1L, groupRepo.countAll())
            assertEquals(2L, featureRepo.countAll())
            assertEquals(1L, featureRepo.countByEnabled(true))
            assertEquals(1L, featureRepo.countByEnabled(false))

            permRepo.grant(UserFeaturePermission(u1, "f1", now, adminId))
            permRepo.grant(UserFeaturePermission(u2, "f1", now, adminId))
            assertEquals(1, permRepo.findByUser(u1).size)
            assertEquals(2, permRepo.findByFeatureId("f1").size)
            assertEquals(2L, permRepo.countByFeatureId("f1"))
            assertEquals(mapOf("f1" to 2L), permRepo.countGroupedByFeatureId())

            summaryRepo.save(StoredFeatureSummary(u1, "f1", 1, 1, "primary", now, mapOf("k" to 1)))
            summaryRepo.save(StoredFeatureSummary(u2, "f1", 1, 2, "success", now.plusSeconds(5), mapOf("k" to 2)))
            assertEquals(2L, summaryRepo.countByFeatureId("f1"))
            assertEquals(mapOf("f1" to 2L), summaryRepo.countGroupedByFeatureId())
            val (page0, total) = summaryRepo.findPageByFeatureId("f1", page = 0, size = 1)
            assertEquals(2L, total)
            assertEquals(1, page0.size)
            assertEquals(u2, page0.single().userId)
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
