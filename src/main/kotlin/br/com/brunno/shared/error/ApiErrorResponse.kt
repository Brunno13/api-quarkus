package br.com.brunno.shared.error

import com.fasterxml.jackson.annotation.JsonInclude

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ApiErrorResponse(
    val title: String,
    val status: Int,
    val detail: String,
    val code: String? = null,
)
