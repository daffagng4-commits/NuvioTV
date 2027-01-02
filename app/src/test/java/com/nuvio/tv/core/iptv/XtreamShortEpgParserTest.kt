package com.nuvio.tv.core.iptv

import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XtreamShortEpgParserTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: XtreamRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val creds = XtreamCredentials(
            serverUrl = server.url("/").toString().trimEnd('/'),
            username = "secretUser",
            password = "secretPassword",
        )
        repository = XtreamRepository(
            okHttpClient = OkHttpClient(),
            credentialsProvider = { creds },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun decodesBase64Utf8AndFallsBackToPlainText() {
        val encoded = Base64.getEncoder().encodeToString("Berita Malam · Spesial".toByteArray(StandardCharsets.UTF_8))
        assertEquals("Berita Malam · Spesial", XtreamShortEpgParser.decodeBase64OrPlain(encoded))
        assertEquals("Sports Center Live", XtreamShortEpgParser.decodeBase64OrPlain("Sports Center Live"))
        assertEquals("", XtreamShortEpgParser.decodeBase64OrPlain("   "))
    }

    @Test
    fun parsesNowAndNextAndHandlesEmptyOrMalformedJson() {
        val b64Now = Base64.getEncoder().encodeToString("Match A vs B".toByteArray(StandardCharsets.UTF_8))
        val b64Next = Base64.getEncoder().encodeToString("Post Match".toByteArray(StandardCharsets.UTF_8))
        val nowSec = 1_700_000_500L
        val json = """
            {
              "epg_listings": [
                {
                  "title": "$b64Now",
                  "description": "Live HD",
                  "start_timestamp": "${nowSec - 500}",
                  "stop_timestamp": "${nowSec + 1000}"
                },
                {
                  "title": "$b64Next",
                  "description": "",
                  "start_timestamp": "${nowSec + 1000}",
                  "stop_timestamp": "${nowSec + 2800}"
                }
              ]
            }
        """.trimIndent()

        val summary = XtreamShortEpgParser.parse(json, nowEpochSec = nowSec, timeZone = TimeZone.getTimeZone("UTC"))
        assertFalse(summary.isEmpty)
        assertEquals("Match A vs B", summary.now?.title)
        assertEquals("Live HD", summary.now?.description)
        assertEquals("Post Match", summary.next?.title)
        assertNull(summary.next?.description)

        assertTrue(XtreamShortEpgParser.parse("{not-json").isEmpty)
        assertTrue(XtreamShortEpgParser.parse("""{"epg_listings":[]}""").isEmpty)
        assertTrue(XtreamShortEpgParser.parse("").isEmpty)
    }

    @Test
    fun buildPlayerApiUrlIncludesStreamIdAndLimitAndRedactsCredentials() {
        val creds = XtreamCredentials("http://iptv.example.com:8080", "myuser", "mypass")
        val url = XtreamUrlBuilder.buildPlayerApiUrl(
            credentials = creds,
            action = XtreamRepository.ACTION_GET_SHORT_EPG,
            streamId = 42,
            limit = 2,
        )
        assertTrue(url.contains("action=get_short_epg"))
        assertTrue(url.contains("stream_id=42"))
        assertTrue(url.contains("limit=2"))
        val redacted = XtreamUrlBuilder.redactForLog(url)
        assertFalse(redacted.contains("myuser"))
        assertFalse(redacted.contains("mypass"))
    }

    @Test
    fun repositoryShortEpgCachesWithTtlAndEnforcesLruMax20() = runBlocking {
        fun body(title: String) = """{"epg_listings":[{"title":"$title","start_timestamp":"1700000000","stop_timestamp":"1700003600"}]}"""

        for (id in 1..21) {
            server.enqueue(MockResponse().setBody(body("Show $id")))
        }

        val first = repository.getShortEpg(streamId = 1, nowMs = 1_000_000L)
        assertEquals("Show 1", first.now?.title)
        assertEquals(1, server.requestCount)

        // Within 3-min TTL -> cache hit, 0 extra requests.
        val cached = repository.getShortEpg(streamId = 1, nowMs = 1_000_000L + 60_000L)
        assertEquals("Show 1", cached.now?.title)
        assertEquals(1, server.requestCount)

        // Fill up to 21 entries -> LRU cap 20 evicts oldest entry.
        for (id in 2..21) {
            assertEquals("Show $id", repository.getShortEpg(streamId = id, nowMs = 1_000_000L).now?.title)
        }
        assertEquals(20, repository.cachedShortEpgIdsSnapshot().size)
        assertFalse(repository.cachedShortEpgIdsSnapshot().contains(1))
    }
}
