package com.nuvio.tv.core.audit

import com.nuvio.tv.core.tmdb.BoundedLruCache
import com.nuvio.tv.core.tmdb.TmdbUserKeyStore
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.OledPauseDimmerPolicy
import com.nuvio.tv.ui.screens.stream.EasyModeRankedStreamsHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiBoxAuditHardeningTest {

    @After
    fun tearDown() {
        EasyModeRankedStreamsHolder.clear()
        TmdbUserKeyStore.setUserKeyForTest(null)
    }

    @Test
    fun `redactForLog masks query parameter api_key and active user key`() {
        val fakeKey = "test_secret_tmdb_key_123456"
        TmdbUserKeyStore.setUserKeyForTest(fakeKey)

        val redactedQuery = TmdbUserKeyStore.redactForLog(
            "HTTP failed for https://api.themoviedb.org/3/movie/10?api_key=abc123XYZ&language=en-US",
        )
        assertFalse(redactedQuery.contains("abc123XYZ"))
        assertTrue(redactedQuery.contains("api_key=<redacted>"))
        assertTrue(redactedQuery.contains("language=en-US"))

        val redactedSecondParam = TmdbUserKeyStore.redactForLog(
            "GET /3/tv/20?language=en&api_key=second_secret_987",
        )
        assertFalse(redactedSecondParam.contains("second_secret_987"))
        assertTrue(redactedSecondParam.contains("api_key=<redacted>"))

        val redactedLiteral = TmdbUserKeyStore.redactForLog(
            "Unexpected error echoing key $fakeKey in body",
        )
        assertFalse(redactedLiteral.contains(fakeKey))
        assertTrue(redactedLiteral.contains("<redacted>"))
    }

    @Test
    fun `EasyModeRankedStreamsHolder enforces MAX_ENTRIES and prunes expired entries`() {
        val baseTime = 1_000_000L
        EasyModeRankedStreamsHolder.set(
            key = "expired_key",
            streams = listOf(fakeStream("Expired")),
            nowMs = baseTime,
            ttlMs = 1_000L,
        )

        // Advance past expired_key TTL and insert MAX_ENTRIES + 2 active items.
        val insertTime = baseTime + 2_000L
        for (i in 1..(EasyModeRankedStreamsHolder.MAX_ENTRIES + 2)) {
            EasyModeRankedStreamsHolder.set(
                key = "k$i",
                streams = listOf(fakeStream("Stream $i")),
                nowMs = insertTime,
                ttlMs = i * 1_000L,
            )
        }

        assertEquals(EasyModeRankedStreamsHolder.MAX_ENTRIES, EasyModeRankedStreamsHolder.size())
        assertTrue(EasyModeRankedStreamsHolder.get("expired_key", insertTime).isEmpty())
        // Oldest expiring keys k1 and k2 must have been evicted first.
        assertTrue(EasyModeRankedStreamsHolder.get("k1", insertTime).isEmpty())
        assertTrue(EasyModeRankedStreamsHolder.get("k2", insertTime).isEmpty())
        assertEquals(1, EasyModeRankedStreamsHolder.get("k3", insertTime).size)
        assertEquals(1, EasyModeRankedStreamsHolder.get("k18", insertTime).size)
    }

    @Test
    fun `BoundedLruCache evicts least recently used entry and supports lookup and clear`() {
        val cache = BoundedLruCache<String, String>(maxEntries = 3)
        cache["a"] = "alpha"
        cache["b"] = "beta"
        cache["c"] = "gamma"

        // Touch "a" so "b" becomes least recently used.
        assertEquals("alpha", cache["a"])
        cache["d"] = "delta"

        assertEquals(3, cache.size())
        assertNull(cache["b"])
        assertEquals("alpha", cache["a"])
        assertEquals("gamma", cache["c"])
        assertEquals("delta", cache["d"])
        assertEquals("delta", cache.firstValueOrNull { it == "d" })

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.firstValueOrNull { true })
    }

    @Test
    fun `oledDimmerGuardMask packs all 32 boolean combinations uniquely`() {
        val masks = mutableSetOf<Int>()
        val bools = listOf(false, true)
        for (enabled in bools) {
            for (playing in bools) {
                for (buffering in bools) {
                    for (hasError in bools) {
                        for (modal in bools) {
                            val mask = OledPauseDimmerPolicy.oledDimmerGuardMask(
                                enabled = enabled,
                                isPlaying = playing,
                                isBuffering = buffering,
                                hasError = hasError,
                                hasBlockingModalOpen = modal,
                            )
                            assertTrue(mask in 0..31)
                            masks.add(mask)
                        }
                    }
                }
            }
        }
        assertEquals(32, masks.size)
    }

    private fun fakeStream(label: String): Stream = Stream(
        name = label,
        title = label,
        description = null,
        url = "https://example.com/$label.mp4",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "TestAddon",
        addonLogo = null,
    )
}
