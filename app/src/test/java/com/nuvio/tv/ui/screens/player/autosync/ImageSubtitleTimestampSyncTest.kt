package com.nuvio.tv.ui.screens.player.autosync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSubtitleTimestampSyncTest {

    private fun buildPgsPcsSegment(objectCount: Int): ByteArray {
        val payloadLen = 11
        val packet = ByteArray(3 + payloadLen)
        packet[0] = 0x16 // PCS segment type
        packet[1] = 0x00
        packet[2] = payloadLen.toByte()
        packet[3 + 10] = objectCount.toByte()
        return packet
    }

    @Test
    fun vobSubIndexedTimelineUsesTimestampsWithoutOcr() {
        assertTrue(EmbeddedSubtitleTimelineLoader.isMatroskaImageSubtitleCodec("S_VOBSUB"))
        assertEquals("VobSub", EmbeddedSubtitleTimelineLoader.matroskaImageReferenceKind("S_VOBSUB"))
        assertEquals("PGS", EmbeddedSubtitleTimelineLoader.matroskaImageReferenceKind("S_HDMV/PGS"))

        val cues = EmbeddedSubtitleTimelineLoader.buildIndexedTimelineForCodecForTest(
            codecId = "S_VOBSUB",
            startAndDurationMs = listOf(
                1_000L to 2_500L,
                5_000L to null,
                10_000L to null,
            ),
        )
        assertEquals(3, cues.size)
        assertEquals(1_000L, cues[0].startTimeMs)
        assertEquals(3_500L, cues[0].endTimeMs)
        assertEquals("", cues[0].text)
        assertEquals(5_000L, cues[1].startTimeMs)
        assertEquals(9_000L, cues[1].endTimeMs)
        assertEquals(10_000L, cues[2].startTimeMs)
        assertEquals(12_000L, cues[2].endTimeMs)
    }

    @Test
    fun pgsIndexedTimelinePairsDisplayAndClearEvents() {
        val cues = EmbeddedSubtitleTimelineLoader.buildIndexedTimelineForCodecForTest(
            codecId = "S_HDMV/PGS",
            startAndDurationMs = listOf(
                10_000L to null,
                13_200L to null,
                20_000L to null,
                22_500L to null,
            ),
            peerDialogueCueCount = 2,
        )
        assertEquals(2, cues.size)
        assertEquals(10_000L, cues[0].startTimeMs)
        assertEquals(13_200L, cues[0].endTimeMs)
        assertEquals(20_000L, cues[1].startTimeMs)
        assertEquals(22_500L, cues[1].endTimeMs)
    }

    @Test
    fun liveImageObserverPairsPgsPcsDisplayAndClearAndTracksVobSub() {
        val observer = LiveImageSubtitleTimestampObserver()
        val display = buildPgsPcsSegment(objectCount = 1)
        val clear = buildPgsPcsSegment(objectCount = 0)

        assertNull(observer.onPgsSample(5_000L, display, 0, display.size))
        val firstCue = observer.onPgsSample(7_400L, clear, 0, clear.size)
        assertNotNull(firstCue)
        assertEquals(5_000L, firstCue!!.startTimeMs)
        assertEquals(7_400L, firstCue.endTimeMs)
        assertEquals("", firstCue.text)

        // Consecutive displays without an explicit clear flush the previous interval.
        assertNull(observer.onPgsSample(10_000L, display, 0, display.size))
        val flushed = observer.onPgsSample(12_200L, display, 0, display.size)
        assertNotNull(flushed)
        assertEquals(10_000L, flushed!!.startTimeMs)
        assertEquals(12_200L, flushed.endTimeMs)

        // VobSub ignores duplicates and emits timestamp-only cues.
        val vob1 = observer.onVobSubSample(15_000L)
        assertNotNull(vob1)
        assertEquals(15_000L, vob1!!.startTimeMs)
        assertEquals(19_000L, vob1.endTimeMs)
        assertNull(observer.onVobSubSample(15_000L))
    }
}
