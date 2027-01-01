package com.nuvio.tv.core.server

import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateKeyConfigServerTest {

    @Test
    fun savesValidKeyWithoutLeakingInStatusOrResponseAndClearsCleanly() {
        var savedKey: String? = null
        val server = TranslateKeyConfigServer(
            isKeyConfiguredProvider = { savedKey != null },
            onKeySaved = { savedKey = it },
            onKeyCleared = { savedKey = null },
            port = 0,
        )
        server.start(5_000, false)
        try {
            val port = server.listeningPort
            val secretKey = "FAKE_TEST_SECRET_KEY_1234567890"

            // Invalid short key rejected
            val bad = post("http://127.0.0.1:$port/api/key", """{"apiKey":"short"}""")
            assertEquals(400, bad.first)
            assertNull(savedKey)

            // Valid key accepted and never echoed back
            val ok = post("http://127.0.0.1:$port/api/key", """{"apiKey":"$secretKey"}""")
            assertEquals(200, ok.first)
            assertEquals(secretKey, savedKey)
            assertFalse("POST /api/key must never echo raw key", ok.second.contains(secretKey))

            // GET /api/status never leaks raw key
            val status = get("http://127.0.0.1:$port/api/status")
            assertEquals(200, status.first)
            assertTrue(status.second.contains("\"configured\":true"))
            assertFalse("GET /api/status must never leak raw key", status.second.contains(secretKey))

            // Clear resets to offline mode
            val cleared = post("http://127.0.0.1:$port/api/key/clear", "{}")
            assertEquals(200, cleared.first)
            assertNull(savedKey)
            val statusAfter = get("http://127.0.0.1:$port/api/status")
            assertTrue(statusAfter.second.contains("\"configured\":false"))
        } finally {
            server.stop()
        }
    }

    private fun get(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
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
}
