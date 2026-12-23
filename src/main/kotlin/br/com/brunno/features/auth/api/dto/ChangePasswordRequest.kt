package br.com.brunno.features.auth.api.dto

import jakarta.validation.constraints.NotBlank
import org.eclipse.microprofile.openapi.annotations.media.Schema

@Schema(description = "Authenticated password change request")
data class ChangePasswordRequest(
    @field:NotBlank(message = "Current password is required")
    @field:Schema(description = "User's current password", writeOnly = true)
    val currentPassword: String,
    @field:NotBlank(message = "New password is required")
    @field:Schema(
        description = "New password (at least 15 Unicode code points, at most 72 UTF-8 bytes, different from current)",
        writeOnly = true,
    )
    val newPassword: String,
) {
    // Prevent accidental disclosure of credentials in application logs.
    override fun toString(): String = "ChangePasswordRequest(currentPassword=[REDACTED], newPassword=[REDACTED])"
}
