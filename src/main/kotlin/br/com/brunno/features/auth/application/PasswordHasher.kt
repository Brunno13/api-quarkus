package br.com.brunno.features.auth.application

interface PasswordHasher {
    fun hash(rawPassword: String): String

    fun verify(
        rawPassword: String,
        encodedHash: String,
    ): Boolean
}

private const val MIN_INITIAL_PASSWORD_CODE_POINTS = 15
private const val MAX_INITIAL_PASSWORD_UTF8_BYTES = 72

/** Shared enrollment password predicate (nonblank, >= 15 code points, <= 72 UTF-8 bytes, valid Unicode). */
internal fun isValidInitialPassword(rawPassword: String): Boolean {
    if (rawPassword.isBlank() || !Charsets.UTF_8.newEncoder().canEncode(rawPassword)) {
        return false
    }
    val codePoints = rawPassword.codePointCount(0, rawPassword.length)
    val utf8Bytes = rawPassword.toByteArray(Charsets.UTF_8).size
    return codePoints >= MIN_INITIAL_PASSWORD_CODE_POINTS && utf8Bytes <= MAX_INITIAL_PASSWORD_UTF8_BYTES
}

/** Apply enrollment rules only when issuing credentials. Existing hashes remain verifiable. */
internal fun PasswordHasher.hashInitialPassword(rawPassword: String): String {
    if (!isValidInitialPassword(rawPassword)) {
        throw InvalidInitialPasswordException()
    }

    return try {
        hash(rawPassword)
    } catch (_: IllegalArgumentException) {
        throw InvalidInitialPasswordException()
    }
}
