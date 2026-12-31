package br.com.brunno.shared.i18n

import java.time.Instant

/** Canonical validation rules for centralized i18n keys and BCP 47 tags (AQK-30). */
object I18nValidation {
    const val MAX_KEY_LENGTH = 128
    const val MAX_LOCALE_TAG_LENGTH = 16
    const val MAX_TEXT_LENGTH = 500
    const val MAX_LOCALES_PER_KEY = 20
    const val MAX_ACCEPT_LANGUAGE_LENGTH = 256
    const val MAX_ACCEPT_LANGUAGE_ENTRIES = 12
    private const val SCRIPT_TAG_SEGMENTS = 3

    private val KEY_REGEX = Regex("^[a-z0-9]+(\\.[a-z0-9_]+){1,7}$")
    private val LOCALE_REGEX = Regex("^[a-z]{2,3}(-[A-Z]{2})?$")
    private val SCRIPT_SUBTAG_REGEX = Regex("^[A-Za-z]{4}$")
    private val REGION_SUBTAG_REGEX = Regex("^[A-Za-z]{2}$")
    private val LANGUAGE_SUBTAG_REGEX = Regex("^[A-Za-z]{2,3}$")
    private val PLACEHOLDER_REGEX = Regex("\\{([a-zA-Z][a-zA-Z0-9_]{0,31})}")

    fun requireKey(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length > MAX_KEY_LENGTH || !KEY_REGEX.matches(trimmed)) {
            throw InvalidI18nDataException("Invalid translation key")
        }
        return trimmed
    }

    fun optionalKey(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }?.let(::requireKey)

    /** Normalizes tags like `pt_br`, `pt-br`, `PT-BR` into canonical `pt-BR`. */
    fun normalizeLocale(raw: String): String? {
        val cleaned = raw.trim().replace('_', '-')
        val parts = if (cleaned.length in 1..MAX_LOCALE_TAG_LENGTH) cleaned.split('-') else emptyList()
        val candidate =
            when (parts.size) {
                1 -> parts[0].lowercase()
                2 -> "${parts[0].lowercase()}-${parts[1].uppercase()}"
                else -> null
            }
        return candidate?.takeIf { LOCALE_REGEX.matches(it) }
    }

    fun requireLocale(raw: String): String {
        val locale = normalizeLocale(raw)
        return locale ?: throw InvalidI18nDataException("Invalid locale tag")
    }

    fun requireTranslations(
        translations: Map<String, String?>,
        defaultLocale: String,
    ): Map<String, String> {
        requireInvalidIf(translations.isEmpty() || translations.size > MAX_LOCALES_PER_KEY) {
            "Invalid translations map size"
        }
        val normalized = LinkedHashMap<String, String>(translations.size)
        for ((rawLocale, rawText) in translations) {
            val locale = requireLocale(rawLocale)
            requireInvalidIf(normalized.containsKey(locale)) { "Duplicate locale in translations" }
            val text = rawText?.trim() ?: throw InvalidI18nDataException("Translation text is required")
            requireInvalidIf(
                text.isEmpty() || text.length > MAX_TEXT_LENGTH || text.any(Char::isISOControl),
            ) { "Invalid translation text" }
            normalized[locale] = text
        }
        requireInvalidIf(!normalized.containsKey(defaultLocale)) { "Default locale translation is required" }
        return normalized
    }

    private fun requireInvalidIf(
        condition: Boolean,
        message: () -> String,
    ) {
        if (condition) throw InvalidI18nDataException(message())
    }

    /**
     * Parses a BCP 47 language range from an incoming `Accept-Language` header,
     * supporting 2-part tags (`pt-BR`) and 3-part tags with script subtag
     * (`pt-Latn-BR`, `zh-Hans-CN`) by collapsing to `(lang-REGION?, baseLang)`.
     */
    internal fun parseLanguageRange(raw: String): Pair<String?, String>? {
        val cleaned = raw.trim().replace('_', '-')
        if (cleaned.length !in 1..MAX_LOCALE_TAG_LENGTH) return null
        val parts = cleaned.split('-')
        val direct = normalizeLocale(cleaned)
        return when {
            direct != null -> {
                direct to direct.substringBefore('-')
            }

            parts.size == SCRIPT_TAG_SEGMENTS &&
                LANGUAGE_SUBTAG_REGEX.matches(parts[0]) &&
                SCRIPT_SUBTAG_REGEX.matches(parts[1]) &&
                REGION_SUBTAG_REGEX.matches(parts[2]) -> {
                val base = parts[0].lowercase()
                "$base-${parts[2].uppercase()}" to base
            }

            parts.size == 2 &&
                LANGUAGE_SUBTAG_REGEX.matches(parts[0]) &&
                SCRIPT_SUBTAG_REGEX.matches(parts[1]) -> {
                null to parts[0].lowercase()
            }

            else -> {
                null
            }
        }
    }

    fun interpolate(
        template: String,
        args: Map<String, String>,
    ): String {
        if (args.isEmpty()) return template
        return PLACEHOLDER_REGEX.replace(template) { match ->
            val name = match.groupValues[1]
            args[name] ?: match.value
        }
    }
}

/** Deterministic, bounded RFC 9110 `Accept-Language` parser and matcher. */
class AcceptLanguageResolver(
    defaultLocale: String,
    supportedLocales: List<String>,
) {
    val defaultLocale: String = I18nValidation.requireLocale(defaultLocale)
    val supportedLocales: List<String> =
        supportedLocales
            .map(I18nValidation::requireLocale)
            .distinct()
            .also { list ->
                require(list.isNotEmpty() && this.defaultLocale in list) {
                    "app.i18n.default-locale must be included in app.i18n.supported-locales"
                }
            }

    private val byLowercase: Map<String, String> = this.supportedLocales.associateBy { it.lowercase() }
    private val byBaseLanguage: Map<String, String> =
        buildMap {
            for (tag in this@AcceptLanguageResolver.supportedLocales) {
                val base = tag.substringBefore('-').lowercase()
                putIfAbsent(base, tag)
            }
        }

    fun resolve(headerValue: String?): String {
        val candidates =
            headerValue
                ?.takeIf { it.isNotBlank() }
                ?.take(I18nValidation.MAX_ACCEPT_LANGUAGE_LENGTH)
                ?.split(',')
                ?.take(I18nValidation.MAX_ACCEPT_LANGUAGE_ENTRIES)
                ?.mapIndexedNotNull { index, token -> parseEntry(token, index) }
                ?.filter { it.quality > 0.0 }
                ?.sortedWith(compareByDescending<Candidate> { it.quality }.thenBy { it.order })
                .orEmpty()
        val matched =
            candidates.firstNotNullOfOrNull { candidate ->
                if (candidate.range == "*") defaultLocale else matchTag(candidate.range)
            }
        return matched ?: defaultLocale
    }

    private fun matchTag(rawTag: String): String? {
        val (full, base) = I18nValidation.parseLanguageRange(rawTag) ?: return null
        return full?.let { byLowercase[it.lowercase()] } ?: byBaseLanguage[base]
    }

    private fun parseEntry(
        token: String,
        order: Int,
    ): Candidate? {
        val parts = token.split(';').map { it.trim() }
        val range = parts.firstOrNull()?.takeIf { it.isNotEmpty() && it.length <= MAX_RANGE_LENGTH }
        val quality = if (range != null) parseQuality(parts.drop(1)) else null
        return if (range != null && quality != null) Candidate(range, quality, order) else null
    }

    private fun parseQuality(params: List<String>): Double? {
        val qValues =
            params.mapNotNull { param ->
                val eqIndex = param.indexOf('=')
                if (eqIndex > 0 && param.substring(0, eqIndex).trim().equals("q", ignoreCase = true)) {
                    param.substring(eqIndex + 1).trim()
                } else {
                    null
                }
            }
        return when {
            qValues.isEmpty() -> 1.0
            qValues.size == 1 && QVALUE_REGEX.matches(qValues[0]) -> qValues[0].toDouble()
            else -> null
        }
    }

    private data class Candidate(
        val range: String,
        val quality: Double,
        val order: Int,
    )

    private companion object {
        const val MAX_RANGE_LENGTH = 16
        val QVALUE_REGEX = Regex("^(?:0(?:\\.[0-9]{1,3})?|1(?:\\.0{1,3})?)$")
    }
}

/** Canonical dictionary entry stored in MongoDB `i18n_messages`. */
data class I18nEntry(
    val key: String,
    val translations: Map<String, String>,
    val system: Boolean = false,
    val updatedAt: Instant,
    val updatedBy: String,
)

/** Port for persistence of centralized i18n entries. */
interface I18nMessageRepository {
    fun findAll(): List<I18nEntry>

    fun countAll(): Long = findAll().size.toLong()

    fun findByKey(key: String): I18nEntry?

    fun save(entry: I18nEntry): I18nEntry

    /**
     * Inserts missing keys and adds missing locales to existing keys without
     * overwriting texts already customized in MongoDB.
     */
    fun seedMissing(
        entries: List<I18nEntry>,
        now: Instant,
    ): Int

    fun deleteByKey(key: String): Boolean
}

/** Reference to a catalog resource using an i18n dictionary key (AQK-32). */
data class I18nUsageReference(
    val type: String,
    val id: String,
    val field: String,
)

/** Optional SPI implemented by modules referencing i18n keys (prevents deleting keys in use). */
fun interface I18nUsageChecker {
    fun isKeyInUse(key: String): Boolean

    fun findUsages(key: String): List<I18nUsageReference> = emptyList()

    fun findAllUsages(): Map<String, List<I18nUsageReference>> = emptyMap()
}

class InvalidI18nDataException(
    message: String,
) : RuntimeException(message)

class I18nKeyNotFoundException : RuntimeException("Translation key not found")

class I18nKeyInUseException : RuntimeException("Translation key is protected or currently in use")

/** Canonical system dictionary keys used across HTTP error responses (AQK-30). */
object MessageKeys {
    const val ERROR_COMMON_INTERNAL = "error.common.internal"
    const val ERROR_COMMON_BAD_REQUEST = "error.common.bad_request"
    const val ERROR_COMMON_NOT_FOUND = "error.common.not_found"
    const val ERROR_COMMON_METHOD_NOT_ALLOWED = "error.common.method_not_allowed"
    const val ERROR_COMMON_NOT_ACCEPTABLE = "error.common.not_acceptable"
    const val ERROR_COMMON_UNSUPPORTED_MEDIA_TYPE = "error.common.unsupported_media_type"
    const val ERROR_COMMON_RATE_LIMIT_EXCEEDED = "error.common.rate_limit_exceeded"

    const val ERROR_AUTH_INVALID_CREDENTIALS = "error.auth.invalid_credentials"
    const val ERROR_AUTH_INVALID_INITIAL_PASSWORD = "error.auth.invalid_initial_password"
    const val ERROR_AUTH_INVALID_PASSWORD = "error.auth.invalid_password"
    const val ERROR_AUTH_INVALID_LOGIN_REQUEST = "error.auth.invalid_login_request"
    const val ERROR_AUTH_INVALID_REFRESH_REQUEST = "error.auth.invalid_refresh_request"
    const val ERROR_AUTH_INVALID_PASSWORD_CHANGE_REQUEST = "error.auth.invalid_password_change_request"
    const val ERROR_AUTH_TOO_MANY_LOGIN_ATTEMPTS = "error.auth.too_many_login_attempts"
    const val ERROR_AUTH_LOGIN_PROCESSING_FAILED = "error.auth.login_processing_failed"
    const val ERROR_AUTH_PASSWORD_CHANGE_FAILED = "error.auth.password_change_failed"
    const val ERROR_AUTH_USER_CREDENTIAL_EXISTS = "error.auth.user_credential_exists"
    const val ERROR_AUTH_USER_NOT_FOUND = "error.auth.user_not_found"
    const val ERROR_AUTH_INVALID_TOKEN = "error.auth.invalid_token"
    const val ERROR_AUTH_WEB_ORIGIN_REJECTED = "error.auth.web_origin_rejected"

    const val ERROR_SESSION_REVOKED = "error.session.revoked"
    const val ERROR_SESSION_NOT_FOUND = "error.session.not_found"
    const val ERROR_SESSION_PROCESSING_FAILED = "error.session.processing_failed"
    const val ERROR_SESSION_INVALID_TOKEN = "error.session.invalid_token"
    const val ERROR_SESSION_INVALID_REFRESH_TOKEN = "error.session.invalid_refresh_token"
    const val ERROR_SESSION_INVALID_INCLUDE_CURRENT = "error.session.invalid_include_current"
    const val ERROR_SESSION_INVALID_ID = "error.session.invalid_id"

    const val ERROR_USER_EMAIL_ALREADY_EXISTS = "error.user.email_already_exists"
    const val ERROR_USER_INVALID_EMAIL_FORMAT = "error.user.invalid_email_format"
    const val ERROR_USER_NOT_FOUND = "error.user.not_found"
    const val ERROR_USER_INVALID_REQUEST = "error.user.invalid_request"
    const val ERROR_USER_CANNOT_MODIFY_SELF = "error.user.cannot_modify_self"
    const val ERROR_USER_LAST_ADMIN_REQUIRED = "error.user.last_admin_required"
    const val ERROR_USER_PROCESSING_FAILED = "error.user.processing_failed"
    const val ERROR_ADMIN_INVALID_PAGINATION = "error.admin.invalid_pagination"

    const val ERROR_PROFILE_INVALID_REQUEST = "error.profile.invalid_request"
    const val ERROR_PROFILE_INVALID_NAME = "error.profile.invalid_name"
    const val ERROR_PROFILE_INVALID_AVATAR = "error.profile.invalid_avatar"
    const val ERROR_PROFILE_USER_NOT_FOUND = "error.profile.user_not_found"
    const val ERROR_PROFILE_AVATAR_NOT_FOUND = "error.profile.avatar_not_found"
    const val ERROR_PROFILE_CONFLICT = "error.profile.conflict"
    const val ERROR_PROFILE_AVATAR_STORAGE_UNAVAILABLE = "error.profile.avatar_storage_unavailable"
    const val ERROR_PROFILE_TOO_MANY_AVATAR_ATTEMPTS = "error.profile.too_many_avatar_attempts"
    const val ERROR_PROFILE_PROCESSING_FAILED = "error.profile.processing_failed"

    const val ERROR_FEATURE_DISABLED = "error.feature.disabled"
    const val ERROR_FEATURE_ACCESS_DENIED = "error.feature.access_denied"
    const val ERROR_MODULE_INVALID_REQUEST = "error.module.invalid_request"
    const val ERROR_MODULE_GROUP_NOT_FOUND = "error.module.group_not_found"
    const val ERROR_MODULE_FEATURE_NOT_FOUND = "error.module.feature_not_found"
    const val ERROR_MODULE_HOME_WIDGET_NOT_FOUND = "error.module.home_widget_not_found"
    const val ERROR_MODULE_USER_NOT_FOUND = "error.module.user_not_found"
    const val ERROR_MODULE_GROUP_NOT_EMPTY = "error.module.group_not_empty"
    const val ERROR_MODULE_RESOURCE_NOT_FOUND = "error.module.resource_not_found"
    const val ERROR_MODULE_PROCESSING_FAILED = "error.module.processing_failed"

    const val ERROR_I18N_INVALID_REQUEST = "error.i18n.invalid_request"
    const val ERROR_I18N_KEY_NOT_FOUND = "error.i18n.key_not_found"
    const val ERROR_I18N_KEY_IN_USE = "error.i18n.key_in_use"
    const val ERROR_I18N_PROCESSING_FAILED = "error.i18n.processing_failed"

    fun sessionReasonKey(reason: String): String =
        when (reason) {
            "Invalid session token" -> ERROR_SESSION_INVALID_TOKEN
            "Invalid refresh token" -> ERROR_SESSION_INVALID_REFRESH_TOKEN
            "Invalid includeCurrent parameter" -> ERROR_SESSION_INVALID_INCLUDE_CURRENT
            "Invalid session id" -> ERROR_SESSION_INVALID_ID
            else -> ERROR_SESSION_INVALID_TOKEN
        }
}
