package br.com.brunno.shared.error

import br.com.brunno.shared.i18n.I18nMessages
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import org.eclipse.microprofile.openapi.annotations.media.Schema

/**
 * Standard JSON error payload returned by `api-quarkus`.
 *
 * `detailKey` and `detailArgs` are internal markers resolved exclusively at
 * the HTTP exit edge (`RequestLocaleFilter`) and never serialized to clients.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ApiErrorResponse(
    val title: String,
    val status: Int,
    val detail: String,
    val code: String? = null,
    @field:JsonIgnore
    @field:Schema(hidden = true)
    val detailKey: String? = null,
    @field:JsonIgnore
    @field:Schema(hidden = true)
    val detailArgs: Map<String, String> = emptyMap(),
) {
    companion object {
        fun localized(
            title: String,
            status: Int,
            detailKey: String,
            code: String? = null,
            args: Map<String, String> = emptyMap(),
        ): ApiErrorResponse =
            ApiErrorResponse(
                title = title,
                status = status,
                detail = I18nMessages.translate(detailKey, "en", args),
                code = code,
                detailKey = detailKey,
                detailArgs = args,
            )
    }
}
