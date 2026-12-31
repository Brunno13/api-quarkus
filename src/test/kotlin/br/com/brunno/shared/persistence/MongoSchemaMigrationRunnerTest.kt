package br.com.brunno.shared.persistence

import com.mongodb.MongoException
import com.mongodb.client.MongoDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class MongoSchemaMigrationRunnerTest {
    @Test
    fun `executes migrations in order and returns outcomes`() {
        val order = mutableListOf<String>()
        val migrations =
            listOf(
                stubMigration("V001__first") {
                    order += "V001__first"
                    MigrationOutcome.ALREADY_APPLIED
                },
                stubMigration("V002__second") {
                    order += "V002__second"
                    MigrationOutcome.APPLIED
                },
            )
        val runner = MongoSchemaMigrationRunner(migrations = migrations, lock = noOpLock())

        val results = runner.run(fakeDatabase("test_db"))

        assertEquals(listOf("V001__first", "V002__second"), order)
        assertEquals(
            mapOf("V001__first" to MigrationOutcome.ALREADY_APPLIED, "V002__second" to MigrationOutcome.APPLIED),
            results,
        )
    }

    @Test
    fun `propagates SchemaMigrationException and stops subsequent migrations`() {
        val order = mutableListOf<String>()
        val migrations =
            listOf(
                stubMigration("V001__bad") {
                    order += "V001__bad"
                    throw SchemaMigrationException("V001__bad", "conflicting index definition: ux_users_email")
                },
                stubMigration("V002__skipped") {
                    order += "V002__skipped"
                    MigrationOutcome.APPLIED
                },
            )
        val runner = MongoSchemaMigrationRunner(migrations = migrations, lock = noOpLock())

        val error = assertThrows(SchemaMigrationException::class.java) { runner.run(fakeDatabase("test_db")) }

        assertEquals("V001__bad", error.migrationId)
        assertTrue(error.reason.contains("conflicting index definition"))
        assertEquals(listOf("V001__bad"), order)
    }

    @Test
    fun `wraps raw MongoException fail closed without leaking credentials`() {
        val migrations =
            listOf(
                stubMigration("V003__auth_sessions") {
                    throw MongoException(13, "not authorized on mongodb://secret-user:secret-pass@host")
                },
            )
        val runner = MongoSchemaMigrationRunner(migrations = migrations, lock = noOpLock())

        val error = assertThrows(SchemaMigrationException::class.java) { runner.run(fakeDatabase("test_db")) }

        assertEquals("V003__auth_sessions", error.migrationId)
        assertTrue(error.reason.contains("code=13"))
        assertTrue(!error.reason.contains("secret-pass"))
        assertNull(error.cause)
    }

    @Test
    fun `wraps raw MongoException from lock acquisition without leaking cause`() {
        val failingLock =
            object : MongoSchemaMigrationLock() {
                override fun <T> withLock(
                    database: MongoDatabase,
                    block: () -> T,
                ): T = throw MongoException(18, "auth failed mongodb://secret:pass@host")
            }
        val runner = MongoSchemaMigrationRunner(migrations = emptyList(), lock = failingLock)

        val error = assertThrows(SchemaMigrationException::class.java) { runner.run(fakeDatabase("test_db")) }

        assertEquals("lock", error.migrationId)
        assertTrue(error.reason.contains("code=18"))
        assertTrue(!error.reason.contains("secret"))
        assertNull(error.cause)
    }

    @Test
    fun `built in migration registry contains V001 through V008 in order`() {
        val ids = MongoSchemaMigrations.all().map { it.id }
        assertEquals(
            listOf(
                "V001__users_email_unique",
                "V002__user_credentials",
                "V003__auth_sessions",
                "V004__auth_sessions_user_index",
                "V005__feature_modules",
                "V006__i18n_messages",
                "V007__auth_sessions_channel",
                "V008__users_admin_indexes",
            ),
            ids,
        )
    }

    private fun stubMigration(
        id: String,
        action: () -> MigrationOutcome,
    ): MongoSchemaMigration =
        object : MongoSchemaMigration {
            override val id: String = id

            override fun execute(database: MongoDatabase): MigrationOutcome = action()
        }

    private fun noOpLock(): MongoSchemaMigrationLock =
        object : MongoSchemaMigrationLock() {
            override fun <T> withLock(
                database: MongoDatabase,
                block: () -> T,
            ): T = block()
        }

    private fun fakeDatabase(name: String): MongoDatabase =
        Proxy.newProxyInstance(
            MongoDatabase::class.java.classLoader,
            arrayOf(MongoDatabase::class.java),
        ) { _, method, _ ->
            if (method.name == "getName") name else error("Unexpected database call: ${method.name}")
        } as MongoDatabase
}
