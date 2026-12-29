package br.com.brunno.features.modules.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class FeatureModelsTest {
    @Test
    fun `canonical icons are valid slugs`() {
        assertEquals(8, FeatureValidation.CANONICAL_ICONS.size)
        for (icon in FeatureValidation.CANONICAL_ICONS) {
            assertEquals(icon, FeatureValidation.requireSlug(icon, "icon"))
        }
    }

    @Test
    fun `validation rejects malformed slugs, versions, negative order, and unsafe payloads`() {
        assertThrows(InvalidModuleDataException::class.java) { FeatureValidation.requireSlug("Bad Slug", "featureId") }
        assertThrows(InvalidModuleDataException::class.java) { FeatureValidation.requireSlug("../evil", "featureId") }
        assertThrows(InvalidModuleDataException::class.java) { FeatureValidation.requireSemVer("1.2") }
        assertThrows(InvalidModuleDataException::class.java) { FeatureValidation.requireSemVer("v1.2.3") }
        assertThrows(InvalidModuleDataException::class.java) { FeatureValidation.requireOrder(-1, "order") }
        assertThrows(InvalidModuleDataException::class.java) { FeatureBadgeTone.fromWire("urgent") }
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.validatePayloadMap(mapOf("x" to Double.NaN), "summary")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.validatePayloadMap(mapOf("x" to "a".repeat(1025)), "summary")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            val deep = (1..7).fold<Int, Map<String, Any?>>(mapOf("leaf" to 1)) { acc, _ -> mapOf("n" to acc) }
            FeatureValidation.validatePayloadMap(deep, "config")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            val tooMany = (1..51).associate { "k$it" to it }
            FeatureValidation.validatePayloadMap(tooMany, "summary")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.validatePayloadMap(mapOf("\$where" to "1"), "summary")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.validatePayloadMap(mapOf("a.b" to 1), "summary")
        }
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.validatePayloadMap(mapOf("a" to 1, " a " to 2), "summary")
        }
        val normalized = FeatureValidation.validatePayloadMap(mapOf(" trimmed " to 1), "summary")
        assertEquals(mapOf("trimmed" to 1), normalized)
        assertThrows(InvalidModuleDataException::class.java) {
            StoredFeatureSummary(
                userId = UUID.randomUUID(),
                featureId = "tasks",
                schemaVersion = 0,
                updatedAt = Instant.EPOCH,
                summary = emptyMap(),
            )
        }
        assertThrows(InvalidModuleDataException::class.java) {
            StoredFeatureSummary(
                userId = UUID.randomUUID(),
                featureId = "tasks",
                schemaVersion = 1,
                badgeCount = -1,
                updatedAt = Instant.EPOCH,
                summary = emptyMap(),
            )
        }
    }

    @Test
    fun `access policy enforces disabled, open, role-based and explicit permission modes`() {
        val openDef =
            FeatureDefinition(
                id = "calendar",
                groupId = "daily",
                titleKey = "feature.calendar.title",
                descriptionKey = "feature.calendar.description",
                icon = "calendar",
                accessMode = FeatureAccessMode.ALL_AUTHENTICATED,
            )
        val restrictedDef =
            openDef.copy(
                id = "reports",
                accessMode = FeatureAccessMode.RESTRICTED,
                allowedRoles = setOf("ADMIN"),
            )
        val disabledDef = openDef.copy(enabled = false)

        assertEquals(FeatureAccessOutcome.DISABLED, FeatureAccessPolicy.evaluate(null, true, setOf("ADMIN"), true))
        assertEquals(
            FeatureAccessOutcome.DISABLED,
            FeatureAccessPolicy.evaluate(disabledDef, true, setOf("ADMIN"), true),
        )
        assertEquals(FeatureAccessOutcome.DISABLED, FeatureAccessPolicy.evaluate(openDef, false, setOf("ADMIN"), true))
        assertEquals(FeatureAccessOutcome.ALLOWED, FeatureAccessPolicy.evaluate(openDef, true, setOf("USER"), false))
        assertEquals(
            FeatureAccessOutcome.ACCESS_DENIED,
            FeatureAccessPolicy.evaluate(restrictedDef, true, setOf("USER"), false),
        )
        assertEquals(
            FeatureAccessOutcome.ALLOWED,
            FeatureAccessPolicy.evaluate(restrictedDef, true, setOf("ADMIN"), false),
        )
        val lowercaseRoles = restrictedDef.copy(allowedRoles = setOf("admin"))
        assertEquals(
            FeatureAccessOutcome.ALLOWED,
            FeatureAccessPolicy.evaluate(lowercaseRoles, true, setOf("ADMIN"), false),
        )
        assertEquals(
            FeatureAccessOutcome.ALLOWED,
            FeatureAccessPolicy.evaluate(restrictedDef, true, setOf("USER"), true),
        )
        assertTrue(FeatureValidation.requireRoles(setOf("admin")).contains("ADMIN"))
        assertEquals("group.daily.title", FeatureValidation.requireI18nKey(" group.daily.title ", "titleKey"))
        assertThrows(InvalidModuleDataException::class.java) {
            FeatureValidation.requireI18nKey("Bad Key!", "titleKey")
        }
    }
}
