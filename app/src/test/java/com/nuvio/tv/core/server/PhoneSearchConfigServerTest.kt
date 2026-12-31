package com.nuvio.tv.core.server

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSearchConfigServerTest {

    @Test
    fun getRootAndIndexHtmlServeMobileSearchPage() {
        val server = PhoneSearchConfigServer(onQuerySubmitted = {}, port = 0)
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            for (path in listOf("/", "/index.html")) {
                val (code, contentType, body) = getWithHeaders("http://127.0.0.1:$port$path")
                assertEquals(200, code)
                assertTrue("Expected text/html for $path, got $contentType", contentType.startsWith("text/html"))
                assertTrue(body.contains("<form id=\"searchForm\">"))
                assertTrue(body.contains("Cari"))
                assertTrue(body.contains("Hapus"))
                assertTrue(body.contains("maxlength=\"120\""))
                assertTrue(body.contains("localStorage"))
                assertFalse("Page must not depend on external http:// CDN", body.contains("src=\"http://"))
                assertFalse("Page must not depend on external https:// CDN", body.contains("src=\"https://"))
                assertFalse("Page must not depend on external stylesheet CDN", body.contains("href=\"http"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun postSearchNormalizesValidQueryAndInvokesCallback() {
        val received = mutableListOf<String>()
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = { received += it },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            val (code, body) = post("http://127.0.0.1:$port/api/search", """{"query":"  Spirited\nAway  "}""")
            assertEquals(200, code)
            assertTrue(body.contains("\"ok\":true"))
            assertTrue(body.contains("\"query\":\"Spirited Away\""))
            assertEquals(listOf("Spirited Away"), received)
        } finally {
            server.stop()
        }
    }

    @Test
    fun postSearchRejectsBlankSpacesOnlyMalformedAndOver120CharsWithoutCallback() {
        val received = mutableListOf<String>()
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = { received += it },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            val over120 = "a".repeat(121)
            val invalidPayloads = listOf(
                """{"query":""}""",
                """{"query":"  \t\n  "}""",
                """{bad json""",
                """{"query":"$over120"}""",
                """{"other":"Spirited Away"}""",
                """{"query":123}""",
            )
            for (payload in invalidPayloads) {
                val (code, body) = post("http://127.0.0.1:$port/api/search", payload)
                assertEquals("Expected 400 for payload=$payload", 400, code)
                assertTrue(body.contains("\"ok\":false"))
            }
            assertTrue("Callback must not fire on invalid queries", received.isEmpty())
        } finally {
            server.stop()
        }
    }

    @Test
    fun keepAliveConnectionSurvivesInvalidPostFollowedByValidGetAndPostAndHandlesClearAndErrors() {
        val received = mutableListOf<String>()
        var clearedCount = 0
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = { received += it },
            onQueryCleared = { clearedCount++ },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                val input = BufferedInputStream(socket.getInputStream())

                // 1) Invalid POST over keep-alive
                val invalidBody = """{"query":"   "}""".toByteArray(StandardCharsets.UTF_8)
                out.write(
                    (
                        "POST /api/search HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${invalidBody.size}\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.write(invalidBody)
                out.flush()
                val resp1 = readHttpResponse(input)
                assertEquals(400, resp1.first)

                // 2) Valid GET on the exact same socket
                out.write(
                    (
                        "GET / HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.flush()
                val resp2 = readHttpResponse(input)
                assertEquals(200, resp2.first)
                assertTrue(resp2.second.contains("searchForm"))

                // 3) Valid POST on the exact same socket
                val validBody = """{"query":"Interstellar"}""".toByteArray(StandardCharsets.UTF_8)
                out.write(
                    (
                        "POST /api/search HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${validBody.size}\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.write(validBody)
                out.flush()
                val resp3 = readHttpResponse(input)
                assertEquals(200, resp3.first)
                assertTrue(resp3.second.contains("Interstellar"))

                // 4) POST /api/clear drains body cleanly
                val clearBody = "{}".toByteArray(StandardCharsets.UTF_8)
                out.write(
                    (
                        "POST /api/clear HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${clearBody.size}\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.write(clearBody)
                out.flush()
                val resp4 = readHttpResponse(input)
                assertEquals(200, resp4.first)
                assertEquals(1, clearedCount)

                // 5) Wrong method -> 405, unknown path -> 404
                out.write(
                    (
                        "GET /api/search HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.flush()
                assertEquals(405, readHttpResponse(input).first)

                out.write(
                    (
                        "GET /does-not-exist HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.ISO_8859_1),
                )
                out.flush()
                assertEquals(404, readHttpResponse(input).first)
            }
            assertEquals(listOf("Interstellar"), received)
        } finally {
            server.stop()
        }
    }

    @Test
    fun sanitizePhoneSearchQueryHandlesControlCharsUnicodeAndExact120Boundary() {
        assertNull(sanitizePhoneSearchQuery(null))
        assertNull(sanitizePhoneSearchQuery(""))
        assertNull(sanitizePhoneSearchQuery("   \r\n\t "))
        assertEquals("Spirited Away", sanitizePhoneSearchQuery("  Spirited\r\n\tAway  "))
        assertEquals("千と千尋の神隠し", sanitizePhoneSearchQuery("  千と千尋の神隠し "))
        assertEquals("기생충", sanitizePhoneSearchQuery("기생충"))
        assertEquals("Pengabdi Setan 2: Communion", sanitizePhoneSearchQuery("Pengabdi  Setan\t2: Communion"))

        val exact120 = "x".repeat(120)
        assertEquals(exact120, sanitizePhoneSearchQuery(exact120))
        assertNull(sanitizePhoneSearchQuery("x".repeat(121)))
    }

    private fun getWithHeaders(url: String): Triple<Int, String, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        val code = conn.responseCode
        val contentType = conn.contentType.orEmpty()
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return Triple(code, contentType, body)
    }

    private fun post(url: String, json: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        val bytes = json.toByteArray(Charsets.UTF_8)
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("Content-Length", bytes.size.toString())
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun readHttpResponse(input: InputStream): Pair<Int, String> {
        val headerBuf = StringBuilder()
        var state = 0
        while (true) {
            val b = input.read()
            if (b == -1) error("Unexpected EOF while reading HTTP headers")
            val c = b.toChar()
            headerBuf.append(c)
            state = when {
                state == 0 && c == '\r' -> 1
                state == 1 && c == '\n' -> 2
                state == 2 && c == '\r' -> 3
                state == 3 && c == '\n' -> 4
                c == '\r' -> 1
                else -> 0
            }
            if (state == 4) break
        }
        val lines = headerBuf.toString().split("\r\n")
        val statusCode = lines.first().split(" ")[1].toInt()
        val contentLength = lines
            .drop(1)
            .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(":")
            ?.trim()
            ?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read <= 0) break
            offset += read
        }
        return statusCode to String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
    }
}
