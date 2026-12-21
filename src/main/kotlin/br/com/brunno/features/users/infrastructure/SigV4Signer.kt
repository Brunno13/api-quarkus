package br.com.brunno.features.users.infrastructure

import java.net.URI
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * AWS Signature Version 4 signing for S3, implemented with the JDK only so
 * the same code runs in JVM and Native images. Only the headers needed for
 * Garage-style object operations are signed.
 */
object SigV4Signer {
    const val SERVICE = "s3"

    data class Credentials(
        val accessKeyId: String,
        val secretAccessKey: String,
    ) {
        override fun toString() = "Credentials([REDACTED])"
    }

    fun sign(
        method: String,
        url: URI,
        headers: Map<String, String>,
        payload: ByteArray,
        credentials: Credentials,
        now: java.time.OffsetDateTime,
        region: String,
        service: String = SERVICE,
    ): Map<String, String> {
        val amzDate =
            now
                .withOffsetSameInstant(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
        val dateStamp = amzDate.take(8)
        val payloadHash = sha256Hex(payload)
        val host = requireNotNull(url.host) { "S3 endpoint has no host" }
        val portSuffix = if (url.port in 1..MAX_PORT && url.port != DEFAULT_PORTS[url.scheme]) ":${url.port}" else ""

        val unsignedHeaders =
            headers.toMutableMap().apply {
                put("host", "$host$portSuffix")
                put("x-amz-content-sha256", payloadHash)
                put("x-amz-date", amzDate)
            }
        val scope = "$dateStamp/$region/$service/aws4_request"
        val signedHeaders =
            unsignedHeaders.keys
                .map { it.lowercase() }
                .sorted()
                .joinToString(";")
        val signature =
            computeSignature(method, url, unsignedHeaders, signedHeaders, payloadHash, credentials, amzDate, scope)

        return mapOf(
            "Host" to "$host$portSuffix",
            "X-Amz-Date" to amzDate,
            "X-Amz-Content-Sha256" to payloadHash,
            "Authorization" to
                "AWS4-HMAC-SHA256 Credential=${credentials.accessKeyId}/$scope, " +
                "SignedHeaders=$signedHeaders, Signature=$signature",
        )
    }

    private fun computeSignature(
        method: String,
        url: URI,
        unsignedHeaders: Map<String, String>,
        signedHeaders: String,
        payloadHash: String,
        credentials: Credentials,
        amzDate: String,
        scope: String,
    ): String {
        val canonicalHeaders =
            unsignedHeaders.entries
                .sortedBy { it.key.lowercase() }
                .joinToString("\n") { "${it.key.lowercase()}:${it.value.trim()}" }
        val canonicalRequest =
            buildString {
                appendLine(method.uppercase())
                appendLine(url.rawPath?.ifEmpty { "/" } ?: "/")
                appendLine(url.rawQuery.orEmpty())
                appendLine(canonicalHeaders)
                appendLine()
                appendLine(signedHeaders)
                append(payloadHash)
            }
        val stringToSign =
            buildString {
                appendLine("AWS4-HMAC-SHA256")
                appendLine(amzDate)
                appendLine(scope)
                append(sha256Hex(canonicalRequest.toByteArray(CHARSET_UTF_8)))
            }
        return hex(hmac(derivingKey(credentials, scope), stringToSign))
    }

    private fun derivingKey(
        credentials: Credentials,
        scope: String,
    ): ByteArray {
        val parts = scope.split("/")
        return hmac(
            hmac(
                hmac(
                    hmac("AWS4${credentials.secretAccessKey}".toByteArray(CHARSET_UTF_8), parts[0]),
                    parts[1],
                ),
                parts[2],
            ),
            "aws4_request",
        )
    }

    private fun hmac(
        key: ByteArray,
        data: String,
    ): ByteArray = hmac(key, data.toByteArray(CHARSET_UTF_8))

    private fun hmac(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(key, HMAC_ALGORITHM))
        return mac.doFinal(data)
    }

    private fun sha256Hex(data: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private const val MAX_PORT = 65535
    private const val HMAC_ALGORITHM = "HmacSHA256"
    private val CHARSET_UTF_8 = Charsets.UTF_8
    private val DEFAULT_PORTS = mapOf("http" to 80, "https" to 443)
}
