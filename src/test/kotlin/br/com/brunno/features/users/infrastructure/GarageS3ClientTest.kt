package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.AvatarNotFoundException
import br.com.brunno.features.users.domain.AvatarStorageException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.ZoneOffset

class GarageS3ClientTest {
    private val settings =
        S3AvatarStorageSettings(
            enabled = true,
            endpoint = "http://s3.example.test:3900",
            region = "us-east-1",
            bucket = "test-bucket",
            pathStyleAccess = true,
            prefix = "avatars/",
            accessKeyId = "test-access-key",
            secretAccessKey = "test-secret-key",
        )

    private val fixedNow: () -> OffsetDateTime = { OffsetDateTime.of(2027, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC) }

    @Test
    fun `put uses path-style URL and signed request`() {
        val transport = RecordingTransport { S3HttpResponse(200, emptyMap(), ByteArray(0)) }
        val client = GarageS3Client(settings, transport, fixedNow)

        client.putObject("avatars/abc", "bytes".toByteArray(), "image/png")

        assertEquals(1, transport.requests.size)
        val request = transport.requests.single()
        assertEquals("PUT", request.method)
        assertEquals("http://s3.example.test:3900/test-bucket/avatars/abc", request.url.toString())
        assertEquals("image/png", request.headers["Content-Type"])
        val accessKey = request.headers["Authorization"]?.substringAfter("Credential=")?.substringBefore('/')
        assertEquals("test-access-key", accessKey)
        assertEquals("20270101T000000Z", request.headers["X-Amz-Date"])
        assertArrayEquals("bytes".toByteArray(), request.body!!)
    }

    @Test
    fun `get returns stored bytes and content type`() {
        val transport =
            RecordingTransport {
                S3HttpResponse(200, mapOf("content-type" to "image/png"), "png-bytes".toByteArray())
            }
        val client = GarageS3Client(settings, transport, fixedNow)

        val stored = client.getObject("avatars/abc")

        assertArrayEquals("png-bytes".toByteArray(), stored.content)
        assertEquals("image/png", stored.contentType)
    }

    @Test
    fun `get maps 404 to AvatarNotFoundException`() {
        val client =
            GarageS3Client(
                settings,
                RecordingTransport { S3HttpResponse(404, emptyMap(), ByteArray(0)) },
                fixedNow,
            )

        assertThrows(AvatarNotFoundException::class.java) { client.getObject("avatars/missing") }
    }

    @Test
    fun `put maps non-2xx to AvatarStorageException`() {
        val client =
            GarageS3Client(
                settings,
                RecordingTransport { S3HttpResponse(403, emptyMap(), ByteArray(0)) },
                fixedNow,
            )

        assertThrows(AvatarStorageException::class.java) {
            client.putObject("avatars/abc", ByteArray(1), "image/png")
        }
    }

    @Test
    fun `delete treats 404 as success`() {
        val client =
            GarageS3Client(
                settings,
                RecordingTransport { S3HttpResponse(404, emptyMap(), ByteArray(0)) },
                fixedNow,
            )

        client.deleteObject("avatars/missing")
    }

    @Test
    fun `keys outside the prefix are rejected`() {
        val client =
            GarageS3Client(
                settings,
                RecordingTransport { S3HttpResponse(200, emptyMap(), ByteArray(0)) },
                fixedNow,
            )

        assertThrows(IllegalArgumentException::class.java) { client.putObject("other/abc", ByteArray(1), "image/png") }
        assertThrows(IllegalArgumentException::class.java) { client.getObject("avatars/../secret") }
    }

    @Test
    fun `incomplete settings fail closed`() {
        val incomplete = settings.copy(bucket = null)

        assertThrows(IllegalStateException::class.java) {
            GarageS3Client(incomplete, RecordingTransport { S3HttpResponse(200, emptyMap(), ByteArray(0)) }, fixedNow)
        }
    }

    @Test
    fun `real JDK transport signs and delivers object requests with the URI host`() {
        val server =
            com.sun.net.httpserver.HttpServer
                .create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val host = "127.0.0.1:${server.address.port}"
        val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val bytes = "test object".toByteArray()
        server.createContext("/test-bucket/avatars/photo") { exchange ->
            exchange.use {
                val headers = it.requestHeaders
                if (headers.getFirst("Host") == host && headers.getFirst("Authorization")?.contains("host;") == true) {
                    requests.add(it.requestMethod)
                }
                val response = if (it.requestMethod == "GET") bytes else it.requestBody.readBytes()
                it.sendResponseHeaders(200, response.size.toLong())
                it.responseBody.write(response)
            }
        }
        server.start()
        try {
            val client = GarageS3Client(settings.copy(endpoint = "http://$host"), HttpClientS3Transport(), fixedNow)
            client.putObject("avatars/photo", bytes, "image/png")
            assertArrayEquals(bytes, client.getObject("avatars/photo").content)
            client.deleteObject("avatars/photo")
            assertEquals(listOf("PUT", "GET", "DELETE"), requests.toList())
        } finally {
            server.stop(0)
        }
    }

    private class RecordingTransport(
        private val handler: (S3HttpRequest) -> S3HttpResponse,
    ) : S3Transport {
        val requests = mutableListOf<S3HttpRequest>()

        override fun send(request: S3HttpRequest): S3HttpResponse {
            requests.add(request)
            return handler(request)
        }
    }
}
