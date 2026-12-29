@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.audiosync

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioTapSafetyTest {
    @Test
    fun disabledFallbackReturnsNotSetAndIsInactiveEvenWithListener() {
        val tap = PlaybackAudioTap(enabledProvider = { false })
        tap.setListener(noOpListener())

        val outputFormat = tap.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))

        assertEquals(AudioProcessor.AudioFormat.NOT_SET, outputFormat)
        assertFalse(tap.isActive())
    }

    @Test
    fun activeSettingWithoutListenerReturnsNotSetAndIsInactive() {
        val tap = PlaybackAudioTap(enabledProvider = { true })

        val outputFormat = tap.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_FLOAT))

        assertEquals(AudioProcessor.AudioFormat.NOT_SET, outputFormat)
        assertFalse(tap.isActive())
    }

    @Test
    fun nonPcmAndPassthroughEncodingsAreRejectedCleanly() {
        val tap = PlaybackAudioTap(enabledProvider = { true })
        tap.setListener(noOpListener())
        val rejectedEncodings = listOf(
            C.ENCODING_AC3,
            C.ENCODING_E_AC3,
            C.ENCODING_E_AC3_JOC,
            C.ENCODING_DTS,
            C.ENCODING_DTS_HD,
            C.ENCODING_DOLBY_TRUEHD,
            C.ENCODING_PCM_8BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_INVALID,
            Format.NO_VALUE,
        )

        for (encoding in rejectedEncodings) {
            val format = AudioProcessor.AudioFormat(48_000, 6, encoding)
            val result = tap.configure(format)
            assertEquals("encoding=$encoding must return NOT_SET", AudioProcessor.AudioFormat.NOT_SET, result)
            assertFalse("encoding=$encoding must keep tap inactive", tap.isActive())
        }
    }

    @Test
    fun validPcmPassesThroughByteForByteAndSwallowsListenerErrors() {
        var calls = 0
        val tap = PlaybackAudioTap(enabledProvider = { true })
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean = true

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    calls++
                    error("simulated analysis failure")
                }
            },
        )
        val inputFormat = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

        assertEquals(inputFormat, tap.configure(inputFormat))
        assertTrue(tap.isActive())

        tap.onPlayheadPositionMs(1_000L)
        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        val expected = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        input.put(expected)
        input.flip()

        tap.queueInput(input)
        val output = tap.getOutput()
        val actual = ByteArray(output.remaining())
        output.get(actual)

        assertEquals(1, calls)
        assertArrayEquals(expected, actual)
    }

    @Test
    fun invalidChannelCountOrSampleRateIsRejectedCleanly() {
        val tap = PlaybackAudioTap(enabledProvider = { true })
        tap.setListener(noOpListener())

        assertEquals(
            AudioProcessor.AudioFormat.NOT_SET,
            tap.configure(AudioProcessor.AudioFormat(48_000, 0, C.ENCODING_PCM_16BIT)),
        )
        assertFalse(tap.isActive())
        assertEquals(
            AudioProcessor.AudioFormat.NOT_SET,
            tap.configure(AudioProcessor.AudioFormat(0, 2, C.ENCODING_PCM_FLOAT)),
        )
        assertFalse(tap.isActive())
    }

    private fun noOpListener() = object : PlaybackPcmListener {
        override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long) = true
        override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) = Unit
    }
}
