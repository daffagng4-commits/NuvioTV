package com.nuvio.tv.ui.screens.player.audiosync

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncFallbackLifecycleTest {
    private class FakeFallback(val id: String, private val events: MutableList<String>) {
        var stopCalls = 0
        var lastRestoreOriginal: Boolean? = null
        var releaseCalls = 0

        fun asHandle(): AudioSyncFallbackRegistry.Handle = object : AudioSyncFallbackRegistry.Handle {
            override fun stop(restoreOriginalOnMpv: Boolean, clearUiSnapshot: Boolean) {
                stopCalls++
                lastRestoreOriginal = restoreOriginalOnMpv
                events += "stop:$id:$restoreOriginalOnMpv"
            }

            override fun release() {
                releaseCalls++
                events += "release:$id"
            }
        }
    }

    @Test
    fun shouldTakeOverWithAudio_rejectsSubtitleUnavailableAndNoFit() {
        assertFalse(shouldTakeOverWithAudio(AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE))
        assertFalse(shouldTakeOverWithAudio(AutoSyncAnalysisOutcome.NO_FIT))
        assertTrue(shouldTakeOverWithAudio(AutoSyncAnalysisOutcome.INCONCLUSIVE))
        assertTrue(shouldTakeOverWithAudio(AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS))
        assertTrue(shouldTakeOverWithAudio(AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE))
        assertTrue(shouldTakeOverWithAudio(null))
        assertEquals(90_000L, AudioSyncFallback.UNMATCHED_REPORT_MS)
    }

    @Test
    fun registry_reusesSameInstanceAndStopsWithoutRemoving() {
        val owner = Any()
        val player = Any()
        val events = mutableListOf<String>()
        var created = 0
        try {
            val first = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video-a.mkv",
                playerIdentity = player,
                factory = {
                    created++
                    FakeFallback("a", events)
                },
                asHandle = { it.asHandle() },
            )
            val second = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video-a.mkv",
                playerIdentity = player,
                factory = {
                    created++
                    FakeFallback("b", events)
                },
                asHandle = { it.asHandle() },
            )

            assertSame(first, second)
            assertEquals(1, created)
            assertTrue(AudioSyncFallbackRegistry.contains(owner))

            AudioSyncFallbackRegistry.stop(owner)

            assertEquals(1, first!!.stopCalls)
            assertEquals(false, first.lastRestoreOriginal)
            assertEquals(0, first.releaseCalls)
            assertTrue(AudioSyncFallbackRegistry.contains(owner))
        } finally {
            AudioSyncFallbackRegistry.release(owner)
        }
    }

    @Test
    fun registry_recreatesAndReleasesOldBeforeCreatingNewWhenSourceUrlChanges() {
        val owner = Any()
        val player = Any()
        val events = mutableListOf<String>()
        try {
            val first = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video-1.mkv",
                playerIdentity = player,
                factory = {
                    events += "create:1"
                    FakeFallback("1", events)
                },
                asHandle = { it.asHandle() },
            )
            val second = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video-2.mkv",
                playerIdentity = player,
                factory = {
                    events += "create:2"
                    FakeFallback("2", events)
                },
                asHandle = { it.asHandle() },
            )

            assertNotSame(first, second)
            assertEquals(1, first!!.releaseCalls)
            assertEquals(0, second!!.releaseCalls)
            assertEquals(listOf("create:1", "release:1", "create:2"), events)
        } finally {
            AudioSyncFallbackRegistry.release(owner)
        }
    }

    @Test
    fun registry_recreatesAndReleasesOldWhenPlayerInstanceChanges() {
        val owner = Any()
        val player1 = Any()
        val player2 = Any()
        val events = mutableListOf<String>()
        try {
            val first = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video.mkv",
                playerIdentity = player1,
                factory = { FakeFallback("p1", events) },
                asHandle = { it.asHandle() },
            )
            val second = AudioSyncFallbackRegistry.getOrCreateManaged(
                owner = owner,
                sourceUrl = "https://example.com/video.mkv",
                playerIdentity = player2,
                factory = { FakeFallback("p2", events) },
                asHandle = { it.asHandle() },
            )

            assertNotSame(first, second)
            assertEquals(1, first!!.releaseCalls)
            assertEquals(0, second!!.releaseCalls)
        } finally {
            AudioSyncFallbackRegistry.release(owner)
        }
    }

    @Test
    fun registry_releaseRemovesEntryAndNullFactoryLeavesNoEntry() {
        val owner = Any()
        val player = Any()
        val events = mutableListOf<String>()

        val instance = AudioSyncFallbackRegistry.getOrCreateManaged(
            owner = owner,
            sourceUrl = "https://example.com/video-1.mkv",
            playerIdentity = player,
            factory = { FakeFallback("1", events) },
            asHandle = { it.asHandle() },
        )
        assertTrue(AudioSyncFallbackRegistry.contains(owner))

        val replacedWithNull = AudioSyncFallbackRegistry.getOrCreateManaged<FakeFallback>(
            owner = owner,
            sourceUrl = "https://example.com/video-2.mkv",
            playerIdentity = player,
            factory = { null },
            asHandle = { error("not called") },
        )
        assertNull(replacedWithNull)
        assertEquals(1, instance!!.releaseCalls)
        assertFalse(AudioSyncFallbackRegistry.contains(owner))

        val createdAgain = AudioSyncFallbackRegistry.getOrCreateManaged(
            owner = owner,
            sourceUrl = "https://example.com/video-2.mkv",
            playerIdentity = player,
            factory = { FakeFallback("2", events) },
            asHandle = { it.asHandle() },
        )
        assertTrue(AudioSyncFallbackRegistry.contains(owner))

        AudioSyncFallbackRegistry.release(owner)

        assertEquals(1, createdAgain!!.releaseCalls)
        assertFalse(AudioSyncFallbackRegistry.contains(owner))

        // Subsequent stop after release must be a safe no-op.
        AudioSyncFallbackRegistry.stop(owner)
        assertEquals(0, createdAgain.stopCalls)
    }
}
