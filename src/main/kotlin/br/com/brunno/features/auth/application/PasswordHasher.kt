package br.com.brunno.features.auth.application

interface PasswordHasher {
    fun hash(rawPassword: String): String

    fun verify(
        rawPassword: String,
        encodedHash: String,
    ): Boolean
}

private const val MIN_INITIAL_PASSWORD_CODE_POINTS = 15

/** Apply enrollment rules only when issuing credentials. Existing hashes remain verifiable. */
internal fun PasswordHasher.hashInitialPassword(rawPassword: String): String {
    if (rawPassword.codePointCount(0, rawPassword.length) < MIN_INITIAL_PASSWORD_CODE_POINTS ||
        !Charsets.UTF_8.newEncoder().canEncode(rawPassword)
    ) {
        throw InvalidInitialPasswordException()
    }

    return try {
        hash(rawPassword)
    } catch (_: IllegalArgumentException) {
        throw InvalidInitialPasswordException()
    }
}
