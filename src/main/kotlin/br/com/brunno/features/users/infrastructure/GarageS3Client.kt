package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.AvatarNotFoundException
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.StoredAvatar
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class S3HttpRequest(
    val method: String,
    val url: URI,
    val headers: Map<String, String>,
    val body: ByteArray?,
)

data class S3HttpResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/** Transport boundary so request construction and signing can be tested without a server. */
fun interface S3Transport {
    fun send(request: S3HttpRequest): S3HttpResponse
}

class HttpClientS3Transport(
    private val httpClient: HttpClient =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .build(),
) : S3Transport {
    override fun send(request: S3HttpRequest): S3HttpResponse {
        val builder =
            HttpRequest
                .newBuilder(request.url)
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
        // Host is part of the canonical signature. The JDK writes it from the URI.
        request.headers.forEach { (name, value) ->
            if (!name.equals("Host", ignoreCase = true)) builder.header(name, value)
        }
        when (request.method) {
            "GET", "HEAD" -> builder.method(request.method, HttpRequest.BodyPublishers.noBody())
            else -> builder.method(request.method, HttpRequest.BodyPublishers.ofByteArray(request.body ?: EMPTY_BODY))
        }
        val response =
            try {
                httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AvatarStorageException(error)
            } catch (error: java.io.IOException) {
                throw AvatarStorageException(error)
            }
        return S3HttpResponse(
            status = response.statusCode(),
            headers =
                response
                    .headers()
                    .map()
                    .entries
                    .associate { (name, values) -> name.lowercase() to values.firstOrNull().orEmpty() },
            body = response.body(),
        )
    }

    private companion object {
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val REQUEST_TIMEOUT_SECONDS = 30L
        val EMPTY_BODY = ByteArray(0)
    }
}

/**
 * Minimal S3 object client for Garage (Put/Get/DeleteObject) over SigV4.
 * Keys are restricted to the configured prefix; the bucket is always sent
 * separately from the endpoint base URL.
 */
class GarageS3Client(
    private val settings: S3AvatarStorageSettings,
    private val transport: S3Transport,
    private val now: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
) {
    init {
        require(settings.enabled) { "GarageS3Client requires enabled storage settings" }
        S3AvatarStorageSettings.requireComplete(settings)
    }

    fun putObject(
        key: String,
        content: ByteArray,
        contentType: String,
    ) {
        requireKey(key)
        val response = execute("PUT", objectUrl(key), mapOf("Content-Type" to contentType), content)
        if (response.status !in SUCCESS_STATUSES) throw AvatarStorageException()
    }

    fun getObject(key: String): StoredAvatar {
        requireKey(key)
        val response = execute("GET", objectUrl(key), emptyMap(), EMPTY_BODY)
        if (response.status == STATUS_NOT_FOUND) throw AvatarNotFoundException()
        if (response.status !in SUCCESS_STATUSES) throw AvatarStorageException()
        return StoredAvatar(
            content = response.body,
            contentType = response.headers["content-type"]?.takeIf { it.isNotBlank() } ?: "application/octet-stream",
        )
    }

    fun deleteObject(key: String) {
        requireKey(key)
        val response = execute("DELETE", objectUrl(key), emptyMap(), EMPTY_BODY)
        if (response.status == STATUS_NOT_FOUND || response.status in SUCCESS_STATUSES) return
        throw AvatarStorageException()
    }

    private fun requireKey(key: String) {
        require(key.startsWith(settings.prefix)) { "Avatar key outside configured prefix" }
        require(key.split("/").none { it.isEmpty() || it == "." || it == ".." }) {
            "Avatar key contains an invalid segment"
        }
    }

    private fun objectUrl(key: String): URI {
        val endpoint = URI(settings.endpoint!!)
        val encodedKey = key.split("/").joinToString("/") { encodeSegment(it) }
        return if (settings.pathStyleAccess) {
            URI(
                endpoint.scheme,
                null,
                endpoint.host,
                endpoint.port,
                "/${settings.bucket}/$encodedKey",
                null,
                null,
            )
        } else {
            URI(
                endpoint.scheme,
                null,
                "${settings.bucket}.${endpoint.host}",
                endpoint.port,
                "/$encodedKey",
                null,
                null,
            )
        }
    }

    private fun execute(
        method: String,
        url: URI,
        extraHeaders: Map<String, String>,
        body: ByteArray,
    ): S3HttpResponse {
        val signed =
            SigV4Signer.sign(
                method = method,
                url = url,
                headers = extraHeaders,
                payload = body,
                credentials =
                    SigV4Signer.Credentials(
                        accessKeyId = settings.accessKeyId!!,
                        secretAccessKey = settings.secretAccessKey!!,
                    ),
                now = now(),
                region = settings.region!!,
            )
        return transport.send(
            S3HttpRequest(method, url, extraHeaders + signed, body.takeIf { it.isNotEmpty() }),
        )
    }

    private fun encodeSegment(segment: String): String {
        val encoded = URLEncoder.encode(segment, Charsets.UTF_8.name())
        return encoded.replace("+", "%20")
    }

    private companion object {
        val SUCCESS_STATUSES = setOf(200, 204)
        const val STATUS_NOT_FOUND = 404
        val EMPTY_BODY = ByteArray(0)
    }
}
