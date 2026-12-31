package br.com.brunno.features.auth.api

import br.com.brunno.features.auth.application.WebAuthPolicy

internal sealed interface RefreshCookieLookup {
    data object Missing : RefreshCookieLookup

    data object InvalidOrDuplicate : RefreshCookieLookup

    data class Valid(
        val token: String,
    ) : RefreshCookieLookup
}

/**
 * Pure RFC 6265 cookie parser and formatter for the WEB refresh token cookie
 * (AQK-31). Cookies are always host-only (no `Domain` attribute), `HttpOnly`,
 * `SameSite=Strict`, and `Secure` in production.
 */
internal object WebRefreshCookieCodec {
    const val SET_COOKIE_HEADER = "Set-Cookie"
    const val COOKIE_HEADER = "Cookie"
    private const val EPOCH_EXPIRES = "Thu, 01 Jan 1970 00:00:00 GMT"
    private val REFRESH_TOKEN_PATTERN = Regex("^[A-Za-z0-9_-]{32,128}$")

    fun extract(
        cookieHeaders: List<String>,
        policy: WebAuthPolicy,
    ): RefreshCookieLookup {
        val matches = mutableListOf<String>()
        val target = policy.cookieName
        for (rawHeader in cookieHeaders) {
            for (part in rawHeader.split(';')) {
                val eqIndex = part.indexOf('=')
                if (eqIndex <= 0) continue
                val name = part.substring(0, eqIndex).trim()
                if (name == target) {
                    matches += part.substring(eqIndex + 1).trim()
                }
            }
        }
        return when {
            matches.isEmpty() -> RefreshCookieLookup.Missing
            matches.size != 1 -> RefreshCookieLookup.InvalidOrDuplicate
            !REFRESH_TOKEN_PATTERN.matches(matches[0]) -> RefreshCookieLookup.InvalidOrDuplicate
            else -> RefreshCookieLookup.Valid(matches[0])
        }
    }

    fun formatSetCookie(
        token: String,
        maxAgeSeconds: Long,
        policy: WebAuthPolicy,
    ): String {
        require(REFRESH_TOKEN_PATTERN.matches(token)) {
            "Issued refresh token has invalid cookie characters"
        }
        return buildString {
            append(policy.cookieName)
            append('=')
            append(token)
            append("; Path=")
            append(policy.cookiePath)
            append("; Max-Age=")
            append(maxAgeSeconds.coerceAtLeast(0L))
            append("; HttpOnly; SameSite=Strict")
            if (policy.cookieSecure) append("; Secure")
        }
    }

    fun formatClearCookie(policy: WebAuthPolicy): String =
        buildString {
            append(policy.cookieName)
            append("=; Path=")
            append(policy.cookiePath)
            append("; Max-Age=0; Expires=")
            append(EPOCH_EXPIRES)
            append("; HttpOnly; SameSite=Strict")
            if (policy.cookieSecure) append("; Secure")
        }
}
