package br.com.brunno.features.modules.infrastructure

import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.shared.features.FeatureSummaryProvider
import br.com.brunno.shared.features.FeatureSummarySnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class CdiFeatureSummarySourceTest {
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000701")
    private val now = Instant.parse("2026-12-27T18:00:00.000Z")

    @Test
    fun `rejects duplicate or invalid provider feature IDs at construction`() {
        val providerA = staticProvider("tasks", badge = 2)
        val providerB = staticProvider("tasks", badge = 5)
        assertThrows(IllegalArgumentException::class.java) {
            CdiFeatureSummarySource(listOf(providerA, providerB), timeoutMillis = 500L)
        }
        assertThrows(InvalidModuleDataException::class.java) {
            CdiFeatureSummarySource(listOf(staticProvider("Invalid Slug", badge = 1)), timeoutMillis = 500L)
        }
    }

    @Test
    fun `invokes provider and isolates slow providers with timeout`() {
        val blocker = CountDownLatch(1)
        val slow =
            object : FeatureSummaryProvider {
                override val featureId: String = "slow"

                override fun summarizeFor(userId: UUID): FeatureSummarySnapshot? {
                    blocker.await(5, TimeUnit.SECONDS)
                    return null
                }
            }
        val source = CdiFeatureSummarySource(listOf(staticProvider("tasks", badge = 3), slow), timeoutMillis = 50L)
        try {
            assertTrue(source.hasProvider("tasks"))
            assertFalse(source.hasProvider("missing"))
            assertEquals(3 to "success", source.badgeFor("tasks", userId))
            assertEquals(1, source.summarizeFor("tasks", userId)?.schemaVersion)
            assertThrows(TimeoutException::class.java) { source.summarizeFor("slow", userId) }
        } finally {
            blocker.countDown()
            source.shutdown()
        }
    }

    private fun staticProvider(
        id: String,
        badge: Int,
    ): FeatureSummaryProvider =
        object : FeatureSummaryProvider {
            override val featureId: String = id

            override fun badgeCountFor(userId: UUID): Int = badge

            override fun badgeToneFor(userId: UUID): String = "success"

            override fun summarizeFor(userId: UUID): FeatureSummarySnapshot =
                FeatureSummarySnapshot(1, badge, "success", now, mapOf("count" to badge))
        }
}
