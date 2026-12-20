package br.com.brunno.features.auth.api.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.eclipse.microprofile.openapi.annotations.media.Schema

/** Refresh request. The opaque token is never logged or cached. */
data class RefreshRequest(
    @field:NotBlank
    @field:Size(min = 32, max = 128)
    @field:Schema(
        description = "Opaque refresh token issued by login or by a previous refresh.",
        minLength = 32,
        maxLength = 128,
    )
    val refreshToken: String,
) {
    override fun toString(): String = "RefreshRequest(refreshToken=[REDACTED])"
}
