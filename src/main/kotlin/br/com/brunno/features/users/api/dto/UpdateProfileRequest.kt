package br.com.brunno.features.users.api.dto

import jakarta.validation.constraints.NotBlank

data class UpdateProfileRequest(
    @field:NotBlank
    val name: String,
)
