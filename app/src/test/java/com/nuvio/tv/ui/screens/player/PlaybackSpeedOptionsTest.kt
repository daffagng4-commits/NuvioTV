package com.nuvio.tv.ui.screens.player

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSpeedOptionsTest {

    @Test
    fun `PLAYBACK_SPEEDS contains expected 14 options strictly ascending and unique`() {
        val expected = listOf(
            0.25f, 0.5f, 0.75f,
            1f, 1.1f, 1.15f, 1.2f, 1.25f, 1.5f, 1.75f,
            2f, 2.25f, 2.5f, 3f,
        )
        assertEquals(expected, PLAYBACK_SPEEDS)
        assertEquals(14, PLAYBACK_SPEEDS.size)
        assertEquals(PLAYBACK_SPEEDS.size, PLAYBACK_SPEEDS.distinct().size)
        assertTrue(PLAYBACK_SPEEDS.zipWithNext { a, b -> a < b }.all { it })
        assertTrue(PLAYBACK_SPEEDS.contains(1f))
        assertTrue(PLAYBACK_SPEEDS.containsAll(listOf(1.1f, 1.15f, 1.2f)))
        assertTrue(PLAYBACK_SPEEDS.containsAll(listOf(2.25f, 2.5f, 3f)))
    }

    @Test
    fun `formatPlaybackSpeedLabel formats cleanly without trailing dot zero`() {
        val cases = listOf(
            0.25f to "0.25x",
            0.5f to "0.5x",
            0.75f to "0.75x",
            1f to "1x",
            1.05f to "1.05x",
            1.1f to "1.1x",
            1.15f to "1.15x",
            1.2f to "1.2x",
            1.25f to "1.25x",
            1.5f to "1.5x",
            1.75f to "1.75x",
            2f to "2x",
            2.25f to "2.25x",
            2.5f to "2.5x",
            3f to "3x",
        )
        cases.forEach { (speed, expected) ->
            assertEquals("Unexpected label for $speed", expected, formatPlaybackSpeedLabel(speed))
        }
    }

    @Test
    fun `formatPlaybackSpeedLabel is independent of device default locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.5x", formatPlaybackSpeedLabel(1.5f))
            assertEquals("1.15x", formatPlaybackSpeedLabel(1.15f))
            assertEquals("2.25x", formatPlaybackSpeedLabel(2.25f))
            assertEquals("3x", formatPlaybackSpeedLabel(3f))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `unified speed control helper returns null at default speed and label otherwise`() {
        assertFalse(isNonDefaultPlaybackSpeed(1f))
        assertFalse(isNonDefaultPlaybackSpeed(1.0001f))
        assertNull(playbackSpeedControlPillLabel(1f))
        assertNull(playbackSpeedControlPillLabel(1.0001f))

        listOf(
            0.25f to "0.25x",
            0.75f to "0.75x",
            1.1f to "1.1x",
            1.15f to "1.15x",
            1.5f to "1.5x",
            2f to "2x",
            3f to "3x",
        ).forEach { (speed, expected) ->
            assertTrue("Expected non-default for $speed", isNonDefaultPlaybackSpeed(speed))
            assertEquals(expected, playbackSpeedControlPillLabel(speed))
        }
    }
}
