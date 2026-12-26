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
    fun `only explicit NoSuchKey means absence`() {
        val error = "<Error><Code>NoSuchKey</Code></Error>".toByteArray()
        val client =
            GarageS3Client(
                settings,
                RecordingTransport { S3HttpResponse(404, emptyMap(), error) },
                fixedNow,
            )

        assertThrows(AvatarNotFoundException::class.java) { client.getObject("avatars/missing") }
        client.deleteObject("avatars/missing")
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
    fun `ambiguous failures never acknowledge a deletion or hide a broken bucket`() {
        val bodies =
            listOf(
                "",
                "<Error><Code>NoSuchBucket</Code></Error>",
                "<html>Not found</html>",
                "<!DOCTYPE Error><Error><Code>NoSuchKey</Code></Error>",
                "<Error><Nested><Code>NoSuchKey</Code></Nested></Error>",
                "<Error><Code>NoSuchKey</Code>",
                "<Error><Code>NoSuchKey</Code><Code>Other</Code></Error>",
            )
        for (body in bodies) {
            val transport = RecordingTransport { S3HttpResponse(404, emptyMap(), body.toByteArray()) }
            val client = GarageS3Client(settings, transport)
            assertThrows(AvatarStorageException::class.java) { client.deleteObject("avatars/photo") }
            assertThrows(AvatarStorageException::class.java) { client.getObject("avatars/photo") }
        }
    }

    @Test
    fun `empty and unexpected success responses are rejected`() {
        val client = GarageS3Client(settings, RecordingTransport { S3HttpResponse(204, emptyMap(), byteArrayOf()) })
        client.deleteObject("avatars/photo")
        assertThrows(AvatarStorageException::class.java) { client.getObject("avatars/photo") }
        val empty = GarageS3Client(settings, RecordingTransport { S3HttpResponse(200, emptyMap(), byteArrayOf()) })
        assertThrows(AvatarStorageException::class.java) { empty.getObject("avatars/photo") }
        assertThrows(AvatarStorageException::class.java) { empty.deleteObject("avatars/photo") }
    }

    @Test
    fun `diagnostics never include signed headers object paths credentials or bytes`() {
        val marker = "private-fixture"
        val headers = mapOf("Authorization" to marker)
        val values =
            listOf(
                settings.copy(accessKeyId = marker, secretAccessKey = marker),
                SigV4Signer.Credentials(marker, marker),
                S3HttpRequest("GET", java.net.URI("https://example.test/$marker"), headers, byteArrayOf(42, 43)),
                S3HttpResponse(200, headers, byteArrayOf(42, 43)),
            )
        for (value in values) {
            val text = value.toString()
            assertEquals(false, marker in text || "42, 43" in text)
        }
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
                if (it.requestMethod == "DELETE") {
                    it.sendResponseHeaders(204, -1)
                } else {
                    it.responseHeaders.add("Content-Type", "image/png")
                    it.sendResponseHeaders(200, response.size.toLong())
                    it.responseBody.write(response)
                }
            }
        }
        server.start()
        try {
            val config =
                io.smallrye.config
                    .SmallRyeConfigBuilder()
                    .withDefaultValues(
                        mapOf(
                            "app.storage.s3.enabled" to "true",
                            "app.storage.s3.endpoint" to "http://$host",
                            "app.storage.s3.bucket" to "test-bucket",
                            "app.storage.s3.region" to "test-region",
                            "app.storage.s3.access-key-id" to "fixture-id",
                            "app.storage.s3.secret-access-key" to "fixture-secret",
                        ),
                    ).build()
            val storage = S3AvatarStorage(config)
            storage.init()
            storage.requireEnabled()
            assertThrows(IllegalArgumentException::class.java) { storage.delete("outside/photo") }
            storage.put("avatars/photo", bytes, "image/png")
            assertArrayEquals(bytes, storage.get("avatars/photo").content)
            storage.delete("avatars/photo")
            assertEquals(listOf("PUT", "GET", "DELETE"), requests.toList())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `real transport bounds chunked downloads and error bodies`() {
        val server =
            com.sun.net.httpserver.HttpServer
                .create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val limit = 2 * 1024 * 1024
        for ((path, size) in mapOf("exact" to limit, "over" to limit + 1, "error" to 16385)) {
            server.createContext("/$path") { exchange ->
                exchange.use {
                    it.sendResponseHeaders(if (path == "error") 404 else 200, 0)
                    it.responseBody.write(ByteArray(size))
                }
            }
        }
        server.start()
        try {
            val transport = HttpClientS3Transport()

            fun get(path: String): S3HttpResponse {
                val url = java.net.URI("http://127.0.0.1:${server.address.port}/$path")
                return transport.send(S3HttpRequest("GET", url, emptyMap(), null))
            }
            assertEquals(limit, get("exact").body.size)
            assertThrows(AvatarStorageException::class.java) { get("over") }
            assertThrows(AvatarStorageException::class.java) { get("error") }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `default HTTP transport pins HTTP_1_1 for broad S3 compatibility`() {
        assertEquals(java.net.http.HttpClient.Version.HTTP_1_1, HttpClientS3Transport().protocolVersion)
    }

    @Test
    fun `parseS3ErrorCode accepts safe codes and rejects unsafe or malformed XML`() {
        assertEquals(
            "AccessDenied",
            S3HttpResponse(403, emptyMap(), "<Error><Code>AccessDenied</Code></Error>".toByteArray())
                .parseS3ErrorCode(),
        )
        assertEquals(
            "SignatureDoesNotMatch",
            S3HttpResponse(403, emptyMap(), "<Error><Code>SignatureDoesNotMatch</Code></Error>".toByteArray())
                .parseS3ErrorCode(),
        )
        assertEquals(
            null,
            S3HttpResponse(403, emptyMap(), "<Error><Code>Bad\nCode</Code></Error>".toByteArray())
                .parseS3ErrorCode(),
        )
        assertEquals(
            null,
            S3HttpResponse(403, emptyMap(), "<Error><Code>${"A".repeat(65)}</Code></Error>".toByteArray())
                .parseS3ErrorCode(),
        )
        assertEquals(
            null,
            S3HttpResponse(500, emptyMap(), ByteArray(16 * 1024 + 1) { 'x'.code.toByte() })
                .parseS3ErrorCode(),
        )
    }

    @Test
    fun `S3 HTTP failures log only operation status and safe error code without leaking secrets`() {
        val bodyMarker = "private-body-fixture"
        val objectKey = "avatars/private-user-photo-key"
        val scenarios =
            listOf(
                Triple(
                    403,
                    "<Error><Code>AccessDenied</Code><Message>$bodyMarker</Message></Error>",
                    "AccessDenied",
                ),
                Triple(
                    403,
                    "<Error><Code>SignatureDoesNotMatch</Code><Message>$bodyMarker</Message></Error>",
                    "SignatureDoesNotMatch",
                ),
                Triple(
                    404,
                    "<Error><Code>NoSuchBucket</Code><Message>$bodyMarker</Message></Error>",
                    "NoSuchBucket",
                ),
                Triple(500, "<html>$bodyMarker</html>", "unknown"),
            )

        val logs =
            captureLogs(GarageS3Client::class.java.name) {
                for ((status, body, _) in scenarios) {
                    val client =
                        GarageS3Client(
                            settings,
                            RecordingTransport { S3HttpResponse(status, emptyMap(), body.toByteArray()) },
                            fixedNow,
                        )
                    assertThrows(AvatarStorageException::class.java) {
                        client.putObject(objectKey, ByteArray(1), "image/png")
                    }
                    assertThrows(AvatarStorageException::class.java) { client.getObject(objectKey) }
                    assertThrows(AvatarStorageException::class.java) { client.deleteObject(objectKey) }
                }
            }

        for ((status, _, expectedCode) in scenarios) {
            for (op in listOf("PUT", "GET", "DELETE")) {
                org.junit.jupiter.api.Assertions.assertTrue(
                    logs.any { it.contains("S3 $op failed (status=$status, code=$expectedCode)") },
                )
            }
        }
        val forbidden =
            listOf(
                bodyMarker,
                objectKey,
                settings.accessKeyId!!,
                settings.secretAccessKey!!,
                settings.endpoint!!,
                settings.bucket!!,
            )
        org.junit.jupiter.api.Assertions.assertTrue(
            logs.none { line -> forbidden.any { secret -> line.contains(secret) } },
        )
    }

    @Test
    fun `S3 GET 200 with invalid content type logs invalid_object without leaking body`() {
        val bodyMarker = "private-body-fixture"
        val client =
            GarageS3Client(
                settings,
                RecordingTransport {
                    S3HttpResponse(200, mapOf("content-type" to "text/plain"), bodyMarker.toByteArray())
                },
                fixedNow,
            )
        val logs =
            captureLogs(GarageS3Client::class.java.name) {
                assertThrows(AvatarStorageException::class.java) { client.getObject("avatars/private-photo") }
            }

        org.junit.jupiter.api.Assertions.assertTrue(
            logs.any { it.contains("S3 GET failed (status=200, code=invalid_object)") },
        )
        org.junit.jupiter.api.Assertions
            .assertTrue(logs.none { it.contains(bodyMarker) })
    }

    @Test
    fun `S3 transport IO failures log only method and exception class without leaking endpoint`() {
        val transport = HttpClientS3Transport()
        val deadUrl = java.net.URI("http://127.0.0.1:1/test-bucket/avatars/secret-key")
        val logs =
            captureLogs(HttpClientS3Transport::class.java.name) {
                assertThrows(AvatarStorageException::class.java) {
                    transport.send(S3HttpRequest("PUT", deadUrl, mapOf("Authorization" to "secret-sig"), ByteArray(1)))
                }
            }

        org.junit.jupiter.api.Assertions
            .assertTrue(logs.any { it.startsWith("S3 PUT failed (error=") })
        for (line in logs) {
            org.junit.jupiter.api.Assertions
                .assertFalse(line.contains("127.0.0.1"))
            org.junit.jupiter.api.Assertions
                .assertFalse(line.contains("secret-key"))
            org.junit.jupiter.api.Assertions
                .assertFalse(line.contains("secret-sig"))
        }
    }

    @Test
    fun `S3 transport request timeout logs HttpTimeoutException without leaking endpoint`() {
        val server =
            com.sun.net.httpserver.HttpServer
                .create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val release = java.util.concurrent.CountDownLatch(1)
        server.createContext("/test-bucket/avatars/slow-key") { exchange ->
            exchange.use {
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        server.start()
        try {
            val transport = HttpClientS3Transport(requestTimeout = java.time.Duration.ofMillis(150))
            val slowUrl = java.net.URI("http://127.0.0.1:${server.address.port}/test-bucket/avatars/slow-key")
            val logs =
                captureLogs(HttpClientS3Transport::class.java.name) {
                    assertThrows(AvatarStorageException::class.java) {
                        transport.send(S3HttpRequest("GET", slowUrl, mapOf("Authorization" to "secret-sig"), null))
                    }
                }

            org.junit.jupiter.api.Assertions.assertTrue(
                logs.any { it.contains("S3 GET failed (error=HttpTimeoutException)") },
            )
            for (line in logs) {
                org.junit.jupiter.api.Assertions
                    .assertFalse(line.contains("127.0.0.1"))
                org.junit.jupiter.api.Assertions
                    .assertFalse(line.contains("slow-key"))
                org.junit.jupiter.api.Assertions
                    .assertFalse(line.contains("secret-sig"))
            }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    private fun captureLogs(
        loggerName: String,
        block: () -> Unit,
    ): List<String> {
        val logger =
            java.util.logging.Logger
                .getLogger(loggerName)
        val records = mutableListOf<String>()
        val handler =
            object : java.util.logging.Handler() {
                override fun publish(record: java.util.logging.LogRecord) {
                    records.add(record.message.orEmpty())
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        handler.level = java.util.logging.Level.ALL
        logger.addHandler(handler)
        try {
            block()
        } finally {
            logger.removeHandler(handler)
        }
        return records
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
