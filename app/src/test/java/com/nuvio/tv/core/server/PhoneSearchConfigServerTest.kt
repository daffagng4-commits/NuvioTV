package com.nuvio.tv.core.server

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSearchConfigServerTest {

    @Test
    fun getRootAndIndexHtmlServeMobileSearchPageAndTriggerClientConnected() {
        val connectedCount = AtomicInteger(0)
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = {},
            onClientConnected = { connectedCount.incrementAndGet() },
            currentQueryProvider = { "Game of Thrones" },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            for (path in listOf("/", "/index.html")) {
                val (code, contentType, body) = getWithHeaders("http://127.0.0.1:$port$path")
                assertEquals(200, code)
                assertTrue("Expected text/html for $path, got $contentType", contentType.startsWith("text/html"))
                assertTrue(body.contains("<form id=\"searchForm\">"))
                assertTrue(body.contains("/api/live"))
                assertTrue(body.contains("Terhubung ke TV"))
                assertTrue(body.contains("Cari"))
                assertTrue(body.contains("Hapus"))
                assertTrue(body.contains("maxlength=\"120\""))
                assertTrue(body.contains("localStorage"))
                assertFalse("Page must not depend on external http:// CDN", body.contains("src=\"http://"))
                assertFalse("Page must not depend on external https:// CDN", body.contains("src=\"https://"))
                assertFalse("Page must not depend on external stylesheet CDN", body.contains("href=\"http"))
            }
            assertEquals(2, connectedCount.get())

            val (statusCode, _, statusBody) = getWithHeaders("http://127.0.0.1:$port/api/status")
            assertEquals(200, statusCode)
            assertTrue(statusBody.contains("\"ok\":true"))
            assertTrue(statusBody.contains("\"query\":\"Game of Thrones\""))
        } finally {
            server.stop()
        }
    }

    @Test
    fun postLiveDeliversRealtimeTextAllowsEmptyClearAndIgnoresOutOfOrderSeq() {
        val liveUpdates = mutableListOf<String>()
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = {},
            onLiveQueryChanged = { liveUpdates += it },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            val r1 = post("http://127.0.0.1:$port/api/live", """{"query":"game ","seq":1}""")
            assertEquals(200, r1.first)
            assertTrue(r1.second.contains("\"query\":\"game \""))

            val r2 = post("http://127.0.0.1:$port/api/live", """{"query":"game of","seq":5}""")
            assertEquals(200, r2.first)
            assertTrue(r2.second.contains("\"query\":\"game of\""))

            val rStale = post("http://127.0.0.1:$port/api/live", """{"query":"game o","seq":3}""")
            assertEquals(200, rStale.first)
            assertTrue(rStale.second.contains("\"ignored\":true"))

            val rEmpty = post("http://127.0.0.1:$port/api/live", """{"query":"","seq":6}""")
            assertEquals(200, rEmpty.first)
            assertTrue(rEmpty.second.contains("\"query\":\"\""))

            val over120 = "a".repeat(121)
            val rTooLong = post("http://127.0.0.1:$port/api/live", """{"query":"$over120","seq":7}""")
            assertEquals(400, rTooLong.first)

            assertEquals(listOf("game ", "game of", ""), liveUpdates)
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
    fun multiSubmitPersistentSessionWorksOverKeepAliveWithoutDisconnect() {
        val liveUpdates = mutableListOf<String>()
        val submitted = mutableListOf<String>()
        var clearedCount = 0
        val server = PhoneSearchConfigServer(
            onQuerySubmitted = { submitted += it },
            onLiveQueryChanged = { liveUpdates += it },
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

                sendPost(out, port, "/api/live", """{"query":"dune","seq":1}""", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                sendPost(out, port, "/api/search", """{"query":"Dune","seq":2}""", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                sendPost(out, port, "/api/live", """{"query":"interstellar ","seq":3}""", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                sendPost(out, port, "/api/search", """{"query":"Interstellar","seq":4}""", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                // Invalid POST followed by GET and clear must keep socket healthy
                sendPost(out, port, "/api/search", """{"query":"   "}""", "keep-alive")
                assertEquals(400, readHttpResponse(input).first)

                sendGet(out, port, "/api/status", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                sendPost(out, port, "/api/clear", """{"seq":6}""", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)

                sendGet(out, port, "/api/search", "keep-alive")
                assertEquals(405, readHttpResponse(input).first)

                sendGet(out, port, "/does-not-exist", "close")
                assertEquals(404, readHttpResponse(input).first)
            }
            assertEquals(listOf("dune", "interstellar "), liveUpdates)
            assertEquals(listOf("Dune", "Interstellar"), submitted)
            assertEquals(1, clearedCount)
        } finally {
            server.stop()
        }
    }

    @Test
    fun sanitizePhoneSearchQueryAndLiveQueryHandleBoundaries() {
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

        // Live sanitizer rules
        assertNull(sanitizePhoneSearchLiveQuery(null))
        assertEquals("", sanitizePhoneSearchLiveQuery(""))
        assertEquals("", sanitizePhoneSearchLiveQuery("   "))
        assertEquals("game ", sanitizePhoneSearchLiveQuery("game "))
        assertEquals("game of ", sanitizePhoneSearchLiveQuery("game   of  "))
        assertEquals("game of ", sanitizePhoneSearchLiveQuery("  game\t\nof  "))
        assertEquals(exact120, sanitizePhoneSearchLiveQuery(exact120))
        assertEquals("x".repeat(119) + " ", sanitizePhoneSearchLiveQuery("x".repeat(119) + " "))
        assertNull(sanitizePhoneSearchLiveQuery("x".repeat(121)))
    }

    @Test
    fun phoneSearchSessionRegistryStopActiveStopsServerAndIsIdempotent() {
        var stoppedCount = 0
        val server = PhoneSearchConfigServer(onQuerySubmitted = {}, port = 0)
        server.start(5_000, false)
        try {
            PhoneSearchSessionRegistry.register(server) { stoppedCount++ }
            assertTrue(PhoneSearchSessionRegistry.hasActiveSession())
            assertTrue(server.isAlive)

            PhoneSearchSessionRegistry.stopActive()
            assertFalse(PhoneSearchSessionRegistry.hasActiveSession())
            assertFalse(server.isAlive)
            assertEquals(1, stoppedCount)

            // Idempotent second stop
            PhoneSearchSessionRegistry.stopActive()
            assertFalse(PhoneSearchSessionRegistry.hasActiveSession())
            assertEquals(1, stoppedCount)
        } finally {
            server.stop()
            PhoneSearchSessionRegistry.stopActive()
        }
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

    private fun sendGet(out: OutputStream, port: Int, path: String, connection: String) {
        out.write(
            (
                "GET $path HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Connection: $connection\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1),
        )
        out.flush()
    }

    private fun sendPost(
        out: OutputStream,
        port: Int,
        path: String,
        json: String,
        connection: String,
    ) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        out.write(
            (
                "POST $path HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: $connection\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1),
        )
        out.write(bytes)
        out.flush()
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
