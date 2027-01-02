package com.nuvio.tv.core.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamUrlBuilderTest {

    @Test
    fun normalizeBaseUrlHandlesMissingSchemePortsTrailingSlashAndPlayerApi() {
        assertEquals("http://iptv.example.com:8080", XtreamUrlBuilder.normalizeBaseUrl("iptv.example.com:8080/"))
        assertEquals("https://iptv.example.com", XtreamUrlBuilder.normalizeBaseUrl("https://iptv.example.com/player_api.php?foo=bar"))
        assertEquals("http://iptv.example.com:8080/sub", XtreamUrlBuilder.normalizeBaseUrl("  http://iptv.example.com:8080/sub/  "))
        assertNull(XtreamUrlBuilder.normalizeBaseUrl(""))
        assertNull(XtreamUrlBuilder.normalizeBaseUrl("http://bad host.com"))
    }

    @Test
    fun buildsPlayerApiAndLivePlaybackUrlsForBothFormats() {
        val creds = XtreamCredentials(
            serverUrl = "http://iptv.example.com:8080/",
            username = "alice user",
            password = "s3cr3t/pass",
            preferredFormat = XtreamStreamFormat.HLS_M3U8,
        )

        val apiUrl = XtreamUrlBuilder.buildPlayerApiUrl(creds, action = "get_live_streams", categoryId = "42")
        assertTrue(apiUrl.startsWith("http://iptv.example.com:8080/player_api.php?"))
        assertTrue(apiUrl.contains("action=get_live_streams"))
        assertTrue(apiUrl.contains("category_id=42"))

        val hlsUrl = XtreamUrlBuilder.buildLiveStreamUrl(creds, 12345)
        assertTrue(hlsUrl.startsWith("http://iptv.example.com:8080/live/"))
        assertTrue(hlsUrl.endsWith("/12345.m3u8"))

        val tsUrl = XtreamUrlBuilder.buildLiveStreamUrl(creds, 12345, XtreamStreamFormat.MPEG_TS)
        assertTrue(tsUrl.endsWith("/12345.ts"))

        val swapped = XtreamUrlBuilder.swapLiveStreamFormat(hlsUrl, XtreamStreamFormat.MPEG_TS)
        assertNotNull(swapped)
        assertEquals(tsUrl, swapped)
        assertNull(XtreamUrlBuilder.swapLiveStreamFormat(tsUrl, XtreamStreamFormat.MPEG_TS))
    }

    @Test
    fun redactForLogStripsUsernameAndPasswordFromUrlsAndErrors() {
        val rawPath = "Failed opening http://iptv.example.com:8080/live/myuser/mypass99/555.m3u8 timeout"
        val redactedPath = XtreamUrlBuilder.redactForLog(rawPath)
        assertFalse(redactedPath.contains("myuser"))
        assertFalse(redactedPath.contains("mypass99"))
        assertTrue(redactedPath.contains("/live/<redacted>/<redacted>/555.m3u8"))

        val rawQuery = "GET http://iptv.example.com/player_api.php?username=myuser&password=mypass99&action=get_live_categories"
        val redactedQuery = XtreamUrlBuilder.redactForLog(rawQuery)
        assertFalse(redactedQuery.contains("myuser"))
        assertFalse(redactedQuery.contains("mypass99"))
        assertTrue(redactedQuery.contains("username=<redacted>"))
        assertTrue(redactedQuery.contains("password=<redacted>"))

        val rawUserInfo = "https://myuser:mypass99@iptv.example.com/live/foo.m3u8"
        val redactedUserInfo = XtreamUrlBuilder.redactForLog(rawUserInfo)
        assertFalse(redactedUserInfo.contains("myuser"))
        assertFalse(redactedUserInfo.contains("mypass99"))
        assertTrue(redactedUserInfo.contains("https://<redacted>@iptv.example.com"))

        val creds = XtreamCredentials("http://iptv.example.com:8080", "myuser", "mypass99")
        assertEquals(XtreamStreamFormat.MPEG_TS, creds.preferredFormat)
        assertEquals(XtreamStreamFormat.MPEG_TS, XtreamStreamFormat.fromNameOrExtension(null))
        assertEquals(XtreamStreamFormat.HLS_M3U8, XtreamStreamFormat.fromNameOrExtension("m3u8"))
        assertFalse(creds.toString().contains("myuser"))
        assertFalse(creds.toString().contains("mypass99"))
    }
}
