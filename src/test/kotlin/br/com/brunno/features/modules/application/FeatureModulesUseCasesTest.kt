package br.com.brunno.features.modules.application

import br.com.brunno.features.modules.domain.FeatureAccessDeniedException
import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureAccessOutcome
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureDefinitionRepository
import br.com.brunno.features.modules.domain.FeatureDisabledException
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureGroupNotFoundException
import br.com.brunno.features.modules.domain.FeatureGroupRepository
import br.com.brunno.features.modules.domain.FeatureNotFoundException
import br.com.brunno.features.modules.domain.FeatureSummaryRepository
import br.com.brunno.features.modules.domain.HomeWidgetNotFoundException
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.features.modules.domain.ModuleConflictException
import br.com.brunno.features.modules.domain.ModuleUserNotFoundException
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import br.com.brunno.features.modules.domain.UserFeaturePermissionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class FeatureModulesUseCasesTest {
    private val now = Instant.parse("2026-12-27T18:00:00.000Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000501")
    private val adminId = UUID.fromString("00000000-0000-0000-0000-000000000502")
    private val unknownUserId = UUID.fromString("00000000-0000-0000-0000-000000000599")
    private val knownUsers = FeatureUserLookup { id -> id == userId || id == adminId }
    private val allKeys = FeatureI18nKeyDirectory { key -> key != "missing.key" }

    private fun resolverFor(store: TestModuleStores) =
        FeatureAccessResolver(
            store.groups,
            store.features,
            store.permissions,
        )

    @Test
    fun `menu orders groups and items, omits unauthorized disabled and empty groups, and keeps minAppVersion`() {
        val store = buildMenuOrderingStore()
        val menu =
            GetAppMenuUseCase(resolverFor(store), store.summaries, FakeSummarySource(), clock)
                .execute(userId, setOf("USER"))

        assertEquals(listOf("daily"), menu.groups.map { it.id })
        val items = menu.groups.single().items
        assertEquals(listOf("tasks", "calendar"), items.map { it.featureId })
        assertEquals("feature.tasks.title", items[0].titleKey)
        assertEquals(3, items[0].badgeCount)
        assertEquals("success", items[0].badgeTone)
        assertEquals("9.9.0", items[1].minAppVersion)
        assertNull(items[1].badgeCount)
        assertNull(items[1].badgeTone)
    }

    private fun buildMenuOrderingStore(): TestModuleStores {
        val store = TestModuleStores()
        store.groups.save(FeatureGroup("support", "group.support.title", order = 3))
        store.groups.save(FeatureGroup("daily", "group.daily.title", order = 1))
        store.groups.save(FeatureGroup("hidden", "group.hidden.title", order = 2, enabled = false))
        store.groups.save(FeatureGroup("empty", "group.empty.title", order = 4))
        store.features.save(menuFeature("calendar", "daily", order = 2, minAppVersion = "9.9.0"))
        store.features.save(menuFeature("tasks", "daily", order = 1, minAppVersion = "1.2.0"))
        store.features.save(menuFeature("secret", "daily", order = 3, accessMode = FeatureAccessMode.RESTRICTED))
        store.features.save(menuFeature("off", "support", order = 1, enabled = false))
        store.summaries.save(
            StoredFeatureSummary(userId, "tasks", 1, badgeCount = 3, badgeTone = "success", now, emptyMap()),
        )
        return store
    }

    private fun menuFeature(
        id: String,
        groupId: String,
        order: Int,
        enabled: Boolean = true,
        minAppVersion: String = "1.0.0",
        accessMode: FeatureAccessMode = FeatureAccessMode.ALL_AUTHENTICATED,
    ) = FeatureDefinition(
        id = id,
        groupId = groupId,
        titleKey = "feature.$id.title",
        descriptionKey = "feature.$id.desc",
        icon = id,
        order = order,
        enabled = enabled,
        minAppVersion = minAppVersion,
        accessMode = accessMode,
    )

    @Test
    fun `disabled group blocks access evaluation, Home list and Home single`() {
        val store = TestModuleStores()
        store.groups.save(FeatureGroup("daily", "group.daily.title", order = 1, enabled = false))
        store.features.save(
            FeatureDefinition(
                "tasks",
                "daily",
                "feature.tasks.title",
                "feature.tasks.desc",
                "tasks",
                order = 1,
                showOnHome = true,
            ),
        )
        store.summaries.save(StoredFeatureSummary(userId, "tasks", 1, 1, null, now, mapOf("count" to 1)))

        val resolver = resolverFor(store)
        val evaluator = EvaluateFeatureAccessUseCase(resolver)
        val homeUseCase = GetAppHomeUseCase(resolver, store.summaries, FakeSummarySource(), clock)

        assertEquals(FeatureAccessOutcome.DISABLED, evaluator.evaluate("tasks", userId, setOf("ADMIN")))
        assertTrue(homeUseCase.executeAll(userId, setOf("ADMIN")).widgets.isEmpty())
        assertThrows(FeatureDisabledException::class.java) {
            homeUseCase.executeSingle("tasks", userId, setOf("ADMIN"))
        }
    }

    @Test
    fun `home prefers live provider over fallback and isolates failing or invalid widgets`() {
        val store = TestModuleStores()
        store.groups.save(FeatureGroup("daily", "group.daily.title", order = 1))
        listOf("tasks" to 1, "reports" to 2, "badtone" to 3, "docs" to 4).forEach { (id, order) ->
            store.features.save(
                FeatureDefinition(
                    id,
                    "daily",
                    "feature.$id.title",
                    "feature.$id.desc",
                    "tasks",
                    order = order,
                    showOnHome = true,
                    homeOrder = order,
                ),
            )
        }
        store.summaries.save(StoredFeatureSummary(userId, "tasks", 1, 9, null, now, mapOf("origin" to "fallback")))
        store.summaries.save(StoredFeatureSummary(userId, "docs", 2, 1, null, now, mapOf("count" to 4)))
        val live =
            mapOf(
                "tasks" to FeatureSummarySource.LiveSummary(1, 3, null, now, mapOf("origin" to "live")),
                "badtone" to FeatureSummarySource.LiveSummary(1, 2, "danger", now, mapOf("ok" to true)),
            )
        val home =
            GetAppHomeUseCase(resolverFor(store), store.summaries, FakeSummarySource(live, setOf("reports")), clock)
                .executeAll(userId, setOf("USER"), "pt-BR")

        assertEquals(listOf("tasks", "reports", "badtone", "docs"), home.widgets.map { it.featureId })
        assertEquals(HomeWidgetStatus.OK, home.widgets[0].status)
        assertEquals("live", home.widgets[0].summary?.get("origin"))
        assertEquals("primary", home.widgets[0].badgeTone)
        assertEquals(HomeWidgetStatus.UNAVAILABLE, home.widgets[1].status)
        assertNull(home.widgets[1].summary)
        assertEquals(HomeWidgetStatus.UNAVAILABLE, home.widgets[2].status)
        assertEquals(4, home.widgets[3].summary?.get("count"))
    }

    @Test
    fun `home single enforces access, showOnHome and returns OK with null summary when empty`() {
        val store = TestModuleStores()
        store.groups.save(FeatureGroup("daily", "group.daily.title", order = 1))
        store.features.save(
            FeatureDefinition(
                "restricted",
                "daily",
                "feature.restricted.title",
                "feature.restricted.desc",
                "inbox",
                showOnHome = true,
                accessMode = FeatureAccessMode.RESTRICTED,
            ),
        )
        store.features.save(
            FeatureDefinition("menuonly", "daily", "feature.menu.title", "feature.menu.desc", "help"),
        )
        store.features.save(
            FeatureDefinition(
                "nodata",
                "daily",
                "feature.nodata.title",
                "feature.nodata.desc",
                "tasks",
                showOnHome = true,
            ),
        )
        val homeUseCase = GetAppHomeUseCase(resolverFor(store), store.summaries, FakeSummarySource(), clock)

        assertThrows(FeatureAccessDeniedException::class.java) {
            homeUseCase.executeSingle("restricted", userId, setOf("USER"))
        }
        assertThrows(FeatureDisabledException::class.java) {
            homeUseCase.executeSingle("missing", userId, setOf("USER"))
        }
        assertThrows(HomeWidgetNotFoundException::class.java) {
            homeUseCase.executeSingle("menuonly", userId, setOf("USER"))
        }
        val emptySingle = homeUseCase.executeSingle("nodata", userId, setOf("USER"))
        assertEquals(HomeWidgetStatus.OK, emptySingle.status)
        assertNull(emptySingle.summary)
        assertTrue(homeUseCase.executeAll(userId, setOf("USER")).widgets.isEmpty())
    }

    @Test
    fun `menu badge provider exception degrades gracefully without failing menu`() {
        val store = TestModuleStores()
        store.groups.save(FeatureGroup("daily", "group.daily.title", order = 1))
        store.features.save(
            FeatureDefinition("tasks", "daily", "feature.tasks.title", "feature.tasks.desc", "tasks", order = 1),
        )

        val menu =
            GetAppMenuUseCase(
                resolverFor(store),
                store.summaries,
                FakeSummarySource(failing = setOf("tasks")),
                clock,
            ).execute(userId, setOf("USER"))
        val item =
            menu.groups
                .single()
                .items
                .single()
        assertNull(item.badgeCount)
        assertNull(item.badgeTone)
    }

    @Test
    fun `admin catalog and access enforce group integrity, i18n keys, user existence and safe cascade deletes`() {
        val store = TestModuleStores()
        val catalog =
            ManageFeatureCatalogUseCase(store.groups, store.features, store.permissions, store.summaries, allKeys)
        val access = ManageFeatureAccessUseCase(store.features, store.permissions, store.summaries, knownUsers, clock)

        assertThrows(InvalidModuleDataException::class.java) {
            catalog.saveGroup(FeatureGroup("bad", "missing.key", order = 1))
        }
        assertThrows(FeatureGroupNotFoundException::class.java) {
            catalog.saveFeature(
                FeatureDefinition("tasks", "daily", "feature.tasks.title", "feature.tasks.desc", "tasks"),
            )
        }
        assertThrows(FeatureNotFoundException::class.java) { access.grant(userId, "tasks", adminId) }

        catalog.saveGroup(FeatureGroup("daily", "group.daily.title", order = 1))
        assertThrows(InvalidModuleDataException::class.java) {
            catalog.saveFeature(FeatureDefinition("tasks", "daily", "missing.key", "feature.tasks.desc", "tasks"))
        }
        catalog.saveFeature(FeatureDefinition("tasks", "daily", "feature.tasks.title", "feature.tasks.desc", "tasks"))
        assertThrows(ModuleConflictException::class.java) { catalog.deleteGroup("daily") }
        assertThrows(ModuleUserNotFoundException::class.java) { access.grant(unknownUserId, "tasks", adminId) }
        assertThrows(ModuleUserNotFoundException::class.java) {
            access.saveFallbackSummary("tasks", unknownUserId, FallbackSummaryCommand(1, 1, null, emptyMap()))
        }

        access.grant(userId, "tasks", adminId)
        val savedSummary =
            access.saveFallbackSummary("tasks", userId, FallbackSummaryCommand(1, null, "neutral", mapOf("open" to 2)))
        assertNull(savedSummary.summary.badgeTone)
        access.saveFallbackSummary("tasks", userId, FallbackSummaryCommand(1, 2, "neutral", mapOf("open" to 2)))
        assertEquals(setOf("tasks"), access.listPermissions(userId))

        catalog.deleteFeature("tasks")
        assertTrue(access.listPermissions(userId).isEmpty())
        assertNull(store.summaries.findByUserAndFeature(userId, "tasks"))

        catalog.deleteGroup("daily")
        assertTrue(catalog.listGroups().isEmpty())
    }

    private class FakeSummarySource(
        private val live: Map<String, FeatureSummarySource.LiveSummary> = emptyMap(),
        private val failing: Set<String> = emptySet(),
    ) : FeatureSummarySource {
        override fun hasProvider(featureId: String): Boolean = featureId in live || featureId in failing

        override fun badgeFor(
            featureId: String,
            userId: UUID,
        ): Pair<Int?, String?> {
            if (featureId in failing) throw IllegalStateException("boom")
            val snap = live[featureId]
            return snap?.badgeCount to snap?.badgeTone
        }

        override fun summarizeFor(
            featureId: String,
            userId: UUID,
        ): FeatureSummarySource.LiveSummary? {
            if (featureId in failing) throw IllegalStateException("boom")
            return live[featureId]
        }
    }

    private class TestModuleStores {
        val groups =
            object : FeatureGroupRepository {
                private val data = LinkedHashMap<String, FeatureGroup>()

                override fun findAll() = data.values.toList()

                override fun findById(id: String) = data[id]

                override fun save(group: FeatureGroup) = group.also { data[it.id] = it }

                override fun deleteById(id: String) = data.remove(id) != null
            }

        val features =
            object : FeatureDefinitionRepository {
                private val data = LinkedHashMap<String, FeatureDefinition>()

                override fun findAll() = data.values.toList()

                override fun findById(id: String) = data[id]

                override fun countByGroupId(groupId: String) = data.values.count { it.groupId == groupId }.toLong()

                override fun save(definition: FeatureDefinition) = definition.also { data[it.id] = it }

                override fun deleteById(id: String) = data.remove(id) != null
            }

        val permissions =
            object : UserFeaturePermissionRepository {
                private val data = HashSet<Pair<UUID, String>>()

                override fun findFeatureIdsByUser(userId: UUID) =
                    data
                        .filter { it.first == userId }
                        .map { it.second }
                        .toSet()

                override fun hasPermission(
                    userId: UUID,
                    featureId: String,
                ) = (userId to featureId) in data

                override fun grant(permission: UserFeaturePermission): UserFeaturePermission {
                    data += permission.userId to permission.featureId
                    return permission
                }

                override fun revoke(
                    userId: UUID,
                    featureId: String,
                ) = data.remove(userId to permissionKey(featureId))

                private fun permissionKey(featureId: String) = featureId

                override fun deleteByFeatureId(featureId: String) {
                    data.removeIf { it.second == featureId }
                }
            }

        val summaries =
            object : FeatureSummaryRepository {
                private val data = HashMap<Pair<UUID, String>, StoredFeatureSummary>()

                override fun findByUserAndFeature(
                    userId: UUID,
                    featureId: String,
                ) = data[userId to featureId]

                override fun findByUser(userId: UUID) =
                    data
                        .filterKeys { it.first == userId }
                        .mapKeys { it.key.second }

                override fun save(summary: StoredFeatureSummary) = summary.also { data[it.userId to it.featureId] = it }

                override fun delete(
                    userId: UUID,
                    featureId: String,
                ) = data.remove(userId to featureId) != null

                override fun deleteByFeatureId(featureId: String) {
                    data.keys.removeIf { it.second == featureId }
                }
            }
    }
}
