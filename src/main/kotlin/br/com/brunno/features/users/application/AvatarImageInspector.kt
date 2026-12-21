package br.com.brunno.features.users.application

import java.io.IOException
import java.nio.BufferUnderflowException

data class ValidatedAvatarImage(
    val contentType: String,
    val width: Int,
    val height: Int,
)

object AvatarImageInspector {
    fun inspect(content: ByteArray): ValidatedAvatarImage {
        validPng(content.size.toLong() in 1..ProfileLimits.MAX_AVATAR_BYTES)
        return try {
            PngAvatarInspector(content).inspect()
        } catch (_: BufferUnderflowException) {
            throw InvalidAvatarException("truncated PNG")
        } catch (_: IOException) {
            throw InvalidAvatarException("invalid PNG data")
        }
    }
}

internal fun validPng(condition: Boolean) {
    if (!condition) throw InvalidAvatarException("invalid PNG")
}
