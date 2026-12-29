package br.com.brunno.shared.i18n

import br.com.brunno.shared.persistence.MongoSchemaMigrations
import com.mongodb.client.MongoClients
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * Real-MongoDB integration tests for AQK-30 `i18n_messages` collection,
 * idempotent non-overwriting seeding and CRUD.
 */
@Tag("mongodb-integration")
class MongoI18nMessageRepositoryIntegrationTest {
    private val now = Instant.parse("2026-12-28T23:00:00.000Z")

    @Test
    fun `seeds missing keys and locales without overwriting customized texts`() =
        withDatabase { client, name ->
            val repo = MongoI18nMessageRepository({ client }, name)
            repo.save(
                I18nEntry(
                    key = MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS,
                    translations = mapOf("en" to "Custom EN"),
                    system = true,
                    updatedAt = now,
                    updatedBy = "admin",
                ),
            )
            val seed =
                listOf(
                    I18nEntry(
                        key = MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS,
                        translations = mapOf("en" to "Invalid credentials", "pt-BR" to "Credenciais inválidas"),
                        system = true,
                        updatedAt = now,
                        updatedBy = I18nSettings.SYSTEM_SEED_ACTOR,
                    ),
                    I18nEntry(
                        key = MessageKeys.ERROR_SESSION_REVOKED,
                        translations = mapOf("en" to "Session is no longer active", "pt-BR" to "Sessão inativa"),
                        system = true,
                        updatedAt = now,
                        updatedBy = I18nSettings.SYSTEM_SEED_ACTOR,
                    ),
                )
            assertEquals(2, repo.seedMissing(seed, now))
            val customized = repo.findByKey(MessageKeys.ERROR_AUTH_INVALID_CREDENTIALS)
            assertEquals("Custom EN", customized?.translations?.get("en"))
            assertEquals("Credenciais inválidas", customized?.translations?.get("pt-BR"))
            assertEquals(0, repo.seedMissing(seed, now))

            // Direct MongoDB edits using non-normalized tags (e.g. pt_br) normalize on read.
            val rawTranslations = org.bson.Document("en", "Revoked").append("pt_br", "Sessão revogada")
            client
                .getDatabase(name)
                .getCollection(MongoI18nMessageRepository.COLLECTION_NAME)
                .updateOne(
                    org.bson.Document("_id", MessageKeys.ERROR_SESSION_REVOKED),
                    org.bson.Document("\$set", org.bson.Document("translations", rawTranslations)),
                )
            val normalized = repo.findByKey(MessageKeys.ERROR_SESSION_REVOKED)
            assertEquals("Sessão revogada", normalized?.translations?.get("pt-BR"))
        }

    @Test
    fun `persists lists and deletes custom i18n entries`() =
        withDatabase { client, name ->
            val repo = MongoI18nMessageRepository({ client }, name)
            repo.save(
                I18nEntry(
                    key = "group.daily.title",
                    translations = mapOf("en" to "Daily", "pt-BR" to "Dia a dia"),
                    system = false,
                    updatedAt = now,
                    updatedBy = UUID.randomUUID().toString(),
                ),
            )
            val loaded = repo.findByKey("group.daily.title")
            assertNotNull(loaded)
            assertEquals("Dia a dia", loaded?.translations?.get("pt-BR"))
            assertEquals(1, repo.findAll().size)
            assertTrue(repo.deleteByKey("group.daily.title"))
            assertNull(repo.findByKey("group.daily.title"))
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
