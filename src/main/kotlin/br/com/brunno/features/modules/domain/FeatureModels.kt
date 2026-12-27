package br.com.brunno.features.modules.domain

import java.time.Instant
import java.util.UUID

enum class FeatureAccessMode {
    ALL_AUTHENTICATED,
    RESTRICTED,
}

enum class FeatureAccessOutcome {
    ALLOWED,
    DISABLED,
    ACCESS_DENIED,
}

enum class FeatureBadgeTone(
    val wireValue: String,
) {
    PRIMARY("primary"),
    SUCCESS("success"),
    NEUTRAL("neutral"),
    ;

    companion object {
        fun fromWire(value: String?): FeatureBadgeTone? =
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                entries.firstOrNull { it.wireValue == raw.lowercase() }
                    ?: throw InvalidModuleDataException("Invalid badge tone")
            }
    }
}

object FeatureValidation {
    const val MAX_TITLE_LENGTH = 80
    const val MAX_DESCRIPTION_LENGTH = 200
    const val MAX_ACTION_LABEL_LENGTH = 40
    const val MAX_ROLE_LENGTH = 40
    const val MAX_ROLES_COUNT = 20
    const val MAX_OBJECT_DEPTH = 6
    const val MAX_OBJECT_KEYS = 50
    const val MAX_LIST_ITEMS = 50
    const val MAX_STRING_LENGTH = 1024

    /**
     * Canonical Design System icon slugs (Doop `Unified Mobile Design System`).
     * Other safe slugs are accepted for forward compatibility; clients must render
     * a neutral fallback icon for slugs they do not know.
     */
    val CANONICAL_ICONS: Set<String> =
        setOf("tasks", "calendar", "inbox", "folder", "chart", "bell", "clock", "help")

    private val SLUG_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
    private val SEMVER_REGEX = Regex("^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")
    private val ROLE_REGEX = Regex("^[A-Z][A-Z0-9_]{0,39}$")

    fun requireSlug(
        value: String,
        field: String,
    ): String {
        val trimmed = value.trim()
        if (!SLUG_REGEX.matches(trimmed)) {
            throw InvalidModuleDataException("Invalid $field identifier")
        }
        return trimmed
    }

    fun requireText(
        value: String,
        field: String,
        maxLength: Int,
    ): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > maxLength) {
            throw InvalidModuleDataException("Invalid $field")
        }
        return trimmed
    }

    fun optionalText(
        value: String?,
        field: String,
        maxLength: Int,
    ): String? {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.length > maxLength) {
            throw InvalidModuleDataException("Invalid $field")
        }
        return trimmed
    }

    fun requireSemVer(value: String): String {
        val trimmed = value.trim()
        if (!SEMVER_REGEX.matches(trimmed)) {
            throw InvalidModuleDataException("Invalid minAppVersion")
        }
        return trimmed
    }

    fun requireOrder(
        value: Int,
        field: String,
    ): Int {
        if (value < 0) {
            throw InvalidModuleDataException("Invalid $field")
        }
        return value
    }

    fun requireRoles(roles: Set<String>): Set<String> {
        if (roles.size > MAX_ROLES_COUNT) {
            throw InvalidModuleDataException("Too many allowedRoles")
        }
        return roles
            .map { raw ->
                val normalized = raw.trim().uppercase()
                if (!ROLE_REGEX.matches(normalized) || normalized.length > MAX_ROLE_LENGTH) {
                    throw InvalidModuleDataException("Invalid role identifier")
                }
                normalized
            }.toSet()
    }

    /**
     * Validates a free-form JSON-like payload and returns its normalized copy
     * (trimmed keys). Only JSON primitives, maps and lists are accepted.
     */
    fun validatePayloadMap(
        map: Map<String, Any?>,
        field: String,
    ): Map<String, Any?> = PayloadSanitizer.sanitizeMap(map, depth = 1, keyBudget = intArrayOf(0), field = field)

    fun requireSchemaVersion(value: Int): Int {
        if (value < 1) throw InvalidModuleDataException("schemaVersion must be positive")
        return value
    }

    fun requireBadgeCount(value: Int?): Int? {
        if (value != null && value < 0) throw InvalidModuleDataException("badgeCount must be non-negative")
        return value
    }
}

private object PayloadSanitizer {
    fun sanitizeMap(
        map: Map<*, *>,
        depth: Int,
        keyBudget: IntArray,
        field: String,
    ): Map<String, Any?> {
        if (depth > FeatureValidation.MAX_OBJECT_DEPTH) {
            throw InvalidModuleDataException("$field exceeds maximum nesting depth")
        }
        val result = LinkedHashMap<String, Any?>(map.size)
        for ((rawKey, rawValue) in map) {
            val key = requirePayloadKey(rawKey, keyBudget, field)
            if (result.containsKey(key)) {
                throw InvalidModuleDataException("Duplicate key in $field")
            }
            result[key] = sanitizeValue(rawValue, depth + 1, keyBudget, field)
        }
        return result
    }

    private fun requirePayloadKey(
        rawKey: Any?,
        keyBudget: IntArray,
        field: String,
    ): String {
        val key =
            (rawKey as? String)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_KEY_LENGTH && isStorageSafeKey(it) }
                ?: throw InvalidModuleDataException("Invalid key in $field")
        keyBudget[0] += 1
        if (keyBudget[0] > FeatureValidation.MAX_OBJECT_KEYS) {
            throw InvalidModuleDataException("$field exceeds maximum key count")
        }
        return key
    }

    private fun isStorageSafeKey(key: String): Boolean = !key.startsWith("$") && '.' !in key && '\u0000' !in key

    private const val MAX_KEY_LENGTH = 64

    private fun sanitizeValue(
        value: Any?,
        depth: Int,
        keyBudget: IntArray,
        field: String,
    ): Any? =
        when (value) {
            null, is Boolean, is Int, is Long -> value
            is Double -> sanitizeFloating(value, field)
            is Float -> sanitizeFloating(value.toDouble(), field)
            is String -> sanitizeString(value, field)
            is Map<*, *> -> sanitizeMap(value, depth, keyBudget, field)
            is List<*> -> sanitizeList(value, depth, keyBudget, field)
            else -> throw InvalidModuleDataException("Unsupported value type in $field")
        }

    private fun sanitizeFloating(
        value: Double,
        field: String,
    ): Double {
        if (!value.isFinite()) throw InvalidModuleDataException("Non-finite number in $field")
        return value
    }

    private fun sanitizeString(
        value: String,
        field: String,
    ): String {
        if (value.length > FeatureValidation.MAX_STRING_LENGTH) {
            throw InvalidModuleDataException("$field string exceeds limit")
        }
        return value
    }

    private fun sanitizeList(
        values: List<*>,
        depth: Int,
        keyBudget: IntArray,
        field: String,
    ): List<Any?> {
        if (depth > FeatureValidation.MAX_OBJECT_DEPTH || values.size > FeatureValidation.MAX_LIST_ITEMS) {
            throw InvalidModuleDataException("$field list exceeds limits")
        }
        return values.map { item -> sanitizeValue(item, depth + 1, keyBudget, field) }
    }
}

data class FeatureGroup(
    val id: String,
    val title: String,
    val description: String? = null,
    val order: Int = 0,
    val enabled: Boolean = true,
) {
    init {
        FeatureValidation.requireSlug(id, "groupId")
        FeatureValidation.requireText(title, "title", FeatureValidation.MAX_TITLE_LENGTH)
        FeatureValidation.optionalText(description, "description", FeatureValidation.MAX_DESCRIPTION_LENGTH)
        FeatureValidation.requireOrder(order, "order")
    }
}

data class FeatureDefinition(
    val id: String,
    val groupId: String,
    val title: String,
    val description: String,
    val icon: String,
    val order: Int = 0,
    val enabled: Boolean = true,
    val minAppVersion: String = "1.0.0",
    val showOnHome: Boolean = false,
    val homeOrder: Int? = null,
    val homeActionLabel: String? = null,
    val accessMode: FeatureAccessMode = FeatureAccessMode.ALL_AUTHENTICATED,
    val allowedRoles: Set<String> = emptySet(),
    val config: Map<String, Any?> = emptyMap(),
) {
    init {
        FeatureValidation.requireSlug(id, "featureId")
        FeatureValidation.requireSlug(groupId, "groupId")
        FeatureValidation.requireText(title, "title", FeatureValidation.MAX_TITLE_LENGTH)
        FeatureValidation.requireText(description, "description", FeatureValidation.MAX_DESCRIPTION_LENGTH)
        FeatureValidation.requireSlug(icon, "icon")
        FeatureValidation.requireOrder(order, "order")
        FeatureValidation.requireSemVer(minAppVersion)
        homeOrder?.let { FeatureValidation.requireOrder(it, "homeOrder") }
        FeatureValidation.optionalText(homeActionLabel, "homeActionLabel", FeatureValidation.MAX_ACTION_LABEL_LENGTH)
        FeatureValidation.requireRoles(allowedRoles)
        FeatureValidation.validatePayloadMap(config, "config")
    }
}

data class UserFeaturePermission(
    val userId: UUID,
    val featureId: String,
    val grantedAt: Instant,
    val grantedBy: UUID,
) {
    init {
        FeatureValidation.requireSlug(featureId, "featureId")
    }
}

data class StoredFeatureSummary(
    val userId: UUID,
    val featureId: String,
    val schemaVersion: Int,
    val badgeCount: Int? = null,
    val badgeTone: String? = null,
    val updatedAt: Instant,
    val summary: Map<String, Any?>,
) {
    init {
        FeatureValidation.requireSlug(featureId, "featureId")
        FeatureValidation.requireSchemaVersion(schemaVersion)
        FeatureValidation.requireBadgeCount(badgeCount)
        FeatureBadgeTone.fromWire(badgeTone)
        FeatureValidation.validatePayloadMap(summary, "summary")
    }
}

/**
 * Pure access evaluation policy for feature definitions.
 * Unknown or disabled definitions, and definitions whose menu group is missing
 * or disabled, always fail closed as [FeatureAccessOutcome.DISABLED].
 */
object FeatureAccessPolicy {
    fun evaluate(
        definition: FeatureDefinition?,
        groupActive: Boolean,
        userRoles: Set<String>,
        hasExplicitPermission: Boolean,
    ): FeatureAccessOutcome =
        when {
            definition == null || !definition.enabled || !groupActive -> {
                FeatureAccessOutcome.DISABLED
            }

            definition.accessMode == FeatureAccessMode.ALL_AUTHENTICATED -> {
                FeatureAccessOutcome.ALLOWED
            }

            hasExplicitPermission || hasAllowedRole(definition, userRoles) -> {
                FeatureAccessOutcome.ALLOWED
            }

            else -> {
                FeatureAccessOutcome.ACCESS_DENIED
            }
        }

    private fun hasAllowedRole(
        definition: FeatureDefinition,
        userRoles: Set<String>,
    ): Boolean {
        val normalized = userRoles.map { it.trim().uppercase() }.toSet()
        return definition.allowedRoles.any { it.trim().uppercase() in normalized }
    }
}

class InvalidModuleDataException(
    message: String,
) : RuntimeException(message)

class FeatureGroupNotFoundException : RuntimeException("Feature group not found")

class FeatureNotFoundException : RuntimeException("Feature not found")

class FeatureDisabledException : RuntimeException("This feature is currently unavailable")

class FeatureAccessDeniedException : RuntimeException("Access to this feature is not permitted")

class HomeWidgetNotFoundException : RuntimeException("Home widget not found")

class ModuleUserNotFoundException : RuntimeException("User not found")

class ModuleConflictException(
    message: String,
) : RuntimeException(message)
