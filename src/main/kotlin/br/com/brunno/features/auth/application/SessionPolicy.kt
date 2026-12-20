package br.com.brunno.features.auth.application

/**
 * Refresh session lifetimes in seconds. The idle deadline slides on every
 * successful rotation; the absolute deadline never does. Invalid values fail
 * closed at configuration resolution.
 */
class SessionPolicy(
    val absoluteTtlSeconds: Long,
    val idleTtlSeconds: Long,
) {
    init {
        require(absoluteTtlSeconds in MIN_TTL_SECONDS..MAX_ABSOLUTE_TTL_SECONDS) {
            "Absolute session lifetime must be between $MIN_TTL_SECONDS and $MAX_ABSOLUTE_TTL_SECONDS seconds"
        }
        require(idleTtlSeconds in MIN_TTL_SECONDS..MAX_IDLE_TTL_SECONDS) {
            "Idle session lifetime must be between $MIN_TTL_SECONDS and $MAX_IDLE_TTL_SECONDS seconds"
        }
        require(idleTtlSeconds <= absoluteTtlSeconds) {
            "Idle session lifetime must not exceed the absolute session lifetime"
        }
    }

    override fun toString(): String = "SessionPolicy(absolute=$absoluteTtlSeconds, idle=$idleTtlSeconds)"

    companion object {
        const val MIN_TTL_SECONDS = 60L
        const val MAX_ABSOLUTE_TTL_SECONDS = 31_536_000L
        const val MAX_IDLE_TTL_SECONDS = 2_592_000L
        const val DEFAULT_ABSOLUTE_TTL_SECONDS = 2_592_000L
        const val DEFAULT_IDLE_TTL_SECONDS = 604_800L
    }
}
