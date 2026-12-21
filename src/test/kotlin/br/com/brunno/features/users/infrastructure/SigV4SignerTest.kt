package br.com.brunno.features.users.infrastructure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class SigV4SignerTest {
    private val credentials =
        SigV4Signer.Credentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY")
    private val now = OffsetDateTime.of(2027, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

    @Test
    fun `signs a path-style GET with a verifiable signature`() {
        val url = URI("http://192.168.31.215:3900/bucket/avatars/abc")
        val signed =
            SigV4Signer.sign(
                method = "GET",
                url = url,
                headers = emptyMap(),
                payload = ByteArray(0),
                credentials = credentials,
                now = now,
                region = "us-east-1",
            )

        assertEquals("192.168.31.215:3900", signed["Host"])
        assertEquals("20270101T000000Z", signed["X-Amz-Date"])
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            signed["X-Amz-Content-Sha256"],
        )

        val expectedSignature =
            expectedSignature(
                method = "GET",
                canonicalUri = "/bucket/avatars/abc",
                canonicalHeaders =
                    "host:192.168.31.215:3900\n" +
                        "x-amz-content-sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\n" +
                        "x-amz-date:20270101T000000Z",
                signedHeaders = "host;x-amz-content-sha256;x-amz-date",
                payloadHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            )
        assertTrue(
            signed["Authorization"]!!.contains("Signature=$expectedSignature"),
            "Authorization was: ${signed["Authorization"]}",
        )
        assertTrue(signed["Authorization"]!!.contains("Credential=AKIDEXAMPLE/20270101/us-east-1/s3/aws4_request"))
    }

    @Test
    fun `signs PUT with content type and payload hash`() {
        val url = URI("https://s3.example.test/bucket/avatars/abc")
        val payload = "fake-png-bytes".toByteArray()
        val signed =
            SigV4Signer.sign(
                method = "PUT",
                url = url,
                headers = mapOf("Content-Type" to "image/png"),
                payload = payload,
                credentials = credentials,
                now = now,
                region = "us-east-1",
            )

        assertTrue(
            signed["Authorization"]!!.contains("SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date"),
        )
        assertTrue(
            signed["X-Amz-Content-Sha256"] != "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        )
    }

    private fun expectedSignature(
        method: String,
        canonicalUri: String,
        canonicalHeaders: String,
        signedHeaders: String,
        payloadHash: String,
    ): String {
        val canonicalRequest =
            buildString {
                appendLine(method)
                appendLine(canonicalUri)
                appendLine()
                appendLine(canonicalHeaders)
                appendLine()
                appendLine(signedHeaders)
                append(payloadHash)
            }
        val scope = "20270101/us-east-1/s3/aws4_request"
        val stringToSign =
            buildString {
                appendLine("AWS4-HMAC-SHA256")
                appendLine("20270101T000000Z")
                appendLine(scope)
                append(sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)))
            }
        val key =
            hmac(
                hmac(
                    hmac(
                        hmac("AWS4${credentials.secretAccessKey}".toByteArray(Charsets.UTF_8), "20270101"),
                        "us-east-1",
                    ),
                    "s3",
                ),
                "aws4_request",
            )
        return hex(hmac(key, stringToSign.toByteArray(Charsets.UTF_8)))
    }

    private fun hmac(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hmac(
        key: ByteArray,
        data: String,
    ): ByteArray = hmac(key, data.toByteArray(Charsets.UTF_8))

    private fun sha256Hex(data: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
