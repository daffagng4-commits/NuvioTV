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

class TmdbKeyConfigServerTest {

    @Test
    fun getRootAndIndexHtmlServePageWithoutExternalCdns() {
        val server = TmdbKeyConfigServer(
            isKeyConfiguredProvider = { false },
            onKeySaved = {},
            onKeyCleared = {},
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            for (path in listOf("/", "/index.html")) {
                val (code, contentType, body) = getWithHeaders("http://127.0.0.1:$port$path")
                assertEquals(200, code)
                assertTrue(contentType.startsWith("text/html"))
                assertTrue(body.contains("TMDB API Key"))
                assertFalse(body.contains("src=\"http://"))
                assertFalse(body.contains("src=\"https://"))
                assertFalse(body.contains("href=\"http"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun savesValidKeyWithoutLeakingAndSurvivesKeepAliveBodyDrain() {
        var savedKey: String? = null
        val server = TmdbKeyConfigServer(
            isKeyConfiguredProvider = { savedKey != null },
            onKeySaved = { savedKey = it },
            onKeyCleared = { savedKey = null },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            val secretKey = "FAKE_TMDB_TEST_KEY_1234567890"

            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                val input = BufferedInputStream(socket.getInputStream())

                // 1) Invalid short key rejected -> 400
                sendPost(out, port, "/api/key", """{"apiKey":"short"}""", "keep-alive")
                assertEquals(400, readHttpResponse(input).first)
                assertNull(savedKey)

                // 2) Valid key saved and never echoed -> 200
                sendPost(out, port, "/api/key", """{"apiKey":"$secretKey"}""", "keep-alive")
                val saveResp = readHttpResponse(input)
                assertEquals(200, saveResp.first)
                assertEquals(secretKey, savedKey)
                assertFalse("POST /api/key must never echo raw key", saveResp.second.contains(secretKey))

                // 3) GET /api/status on same socket never leaks raw key
                sendGet(out, port, "/api/status", "keep-alive")
                val statusResp = readHttpResponse(input)
                assertEquals(200, statusResp.first)
                assertTrue(statusResp.second.contains("\"configured\":true"))
                assertFalse("GET /api/status must never leak raw key", statusResp.second.contains(secretKey))

                // 4) POST /api/key/clear drains "{}" cleanly
                sendPost(out, port, "/api/key/clear", "{}", "keep-alive")
                assertEquals(200, readHttpResponse(input).first)
                assertNull(savedKey)

                // 5) GET /api/status confirms cleared
                sendGet(out, port, "/api/status", "close")
                val statusAfter = readHttpResponse(input)
                assertEquals(200, statusAfter.first)
                assertTrue(statusAfter.second.contains("\"configured\":false"))
            }
        } finally {
            server.stop()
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

    private fun sendGet(out: java.io.OutputStream, port: Int, path: String, connection: String) {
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
        out: java.io.OutputStream,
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
