@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.audiosync

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioTapSafetyTest {
    @Test
    fun disabledFallbackIsInactiveAndPassesThroughWithoutCallingListener() {
        var listenerCalls = 0
        var sinkCalls = 0
        val tap = PlaybackAudioTap(
            sink = sink { buffer, _, _ ->
                sinkCalls++
                buffer.position(buffer.limit())
                true
            },
            enabledProvider = { false },
        )
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean {
                    listenerCalls++
                    return true
                }

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    listenerCalls++
                }
            },
        )

        tap.configure(pcmFormat(C.ENCODING_PCM_16BIT, channels = 2), 0, null)

        assertFalse(tap.isActive())
        assertTrue(tap.handleBuffer(ByteBuffer.allocate(16), 1_000_000L, 1))
        assertEquals(1, sinkCalls)
        assertEquals(0, listenerCalls)
    }

    @Test
    fun activeSettingWithoutListenerIsInactiveAndPassesThrough() {
        var sinkCalls = 0
        val tap = PlaybackAudioTap(
            sink = sink { buffer, _, _ ->
                sinkCalls++
                buffer.position(buffer.limit())
                true
            },
            enabledProvider = { true },
        )

        tap.configure(pcmFormat(C.ENCODING_PCM_FLOAT, channels = 6), 0, null)

        assertFalse(tap.isActive())
        assertTrue(tap.handleBuffer(ByteBuffer.allocate(96), 2_000_000L, 1))
        assertEquals(1, sinkCalls)
    }

    @Test
    fun configureWhileDisabledAndNullThenEnableAndFlushActivatesTap() {
        var enabled = false
        val receivedTimes = mutableListOf<Long>()
        val tap = PlaybackAudioTap(
            sink = sink { buffer, _, _ ->
                buffer.position(buffer.limit())
                true
            },
            enabledProvider = { enabled },
        )

        // Configured before the user enables fallback or AudioSyncFallback attaches its listener.
        tap.configure(pcmFormat(C.ENCODING_PCM_16BIT, channels = 2), 0, null)
        assertFalse(tap.isActive())
        assertTrue(tap.handleBuffer(ByteBuffer.allocate(16), 10_000_000L, 1))
        assertTrue(receivedTimes.isEmpty())

        enabled = true
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long) = true

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    receivedTimes += mediaTimeUs
                }
            },
        )
        tap.flush()

        assertTrue(tap.isActive())
        assertTrue(tap.handleBuffer(ByteBuffer.allocate(16), 12_345_000L, 1))
        assertEquals(listOf(12_345_000L), receivedTimes)
    }

    @Test
    fun nonPcmAndPassthroughEncodingsAreRejectedCleanly() {
        var listenerCalls = 0
        val tap = PlaybackAudioTap(
            sink = sink { buffer, _, _ ->
                buffer.position(buffer.limit())
                true
            },
            enabledProvider = { true },
        )
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean {
                    listenerCalls++
                    return true
                }

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    listenerCalls++
                }
            },
        )

        val rejectedFormats = listOf(
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).setChannelCount(8).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD).setChannelCount(8).setSampleRate(48_000).build(),
            pcmFormat(C.ENCODING_PCM_8BIT, channels = 2),
            pcmFormat(C.ENCODING_PCM_24BIT, channels = 2),
            pcmFormat(C.ENCODING_INVALID, channels = 2),
            pcmFormat(Format.NO_VALUE, channels = 2),
            pcmFormat(C.ENCODING_PCM_16BIT, channels = 0),
            pcmFormat(C.ENCODING_PCM_FLOAT, channels = 2, sampleRate = 0),
        )

        for (format in rejectedFormats) {
            tap.configure(format, 0, null)
            assertFalse("format=$format must keep tap inactive", tap.isActive())
            assertTrue(tap.handleBuffer(ByteBuffer.allocate(32), 5_000_000L, 1))
        }
        assertEquals(0, listenerCalls)
    }

    @Test
    fun outputStreamOffsetIsSubtractedAndResetClearsConfiguredFormat() {
        val receivedTimes = mutableListOf<Long>()
        val tap = PlaybackAudioTap(
            sink = sink { buffer, _, _ ->
                buffer.position(buffer.limit())
                true
            },
            enabledProvider = { true },
        )
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long) = true

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    receivedTimes += mediaTimeUs
                }
            },
        )

        tap.configure(pcmFormat(C.ENCODING_PCM_16BIT, channels = 2), 0, null)
        tap.setOutputStreamOffsetUs(1_000_000L)
        assertTrue(tap.handleBuffer(ByteBuffer.allocate(16), 5_000_000L, 1))
        assertEquals(listOf(4_000_000L), receivedTimes)

        tap.reset()
        assertFalse(tap.isActive())
    }

    @Test
    fun validPcmPassesThroughUntouchedAndSwallowsListenerErrors() {
        var calls = 0
        val expected = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        var actual = ByteArray(0)
        var forwardedPts = -1L
        val tap = PlaybackAudioTap(
            sink = sink { buffer, ptsUs, _ ->
                forwardedPts = ptsUs
                actual = ByteArray(buffer.remaining())
                buffer.get(actual)
                true
            },
            enabledProvider = { true },
        )
        tap.setListener(
            object : PlaybackPcmListener {
                override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean = true

                override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                    calls++
                    assertEquals(7_500_000L, mediaTimeUs)
                    error("simulated analysis failure")
                }
            },
        )
        tap.configure(pcmFormat(C.ENCODING_PCM_16BIT, channels = 2), 0, null)
        assertTrue(tap.isActive())

        val input = ByteBuffer.allocateDirect(expected.size).order(ByteOrder.nativeOrder())
        input.put(expected)
        input.flip()

        assertTrue(tap.handleBuffer(input, 7_500_000L, 1))
        assertEquals(1, calls)
        assertEquals(7_500_000L, forwardedPts)
        assertArrayEquals(expected, actual)
    }

    private fun pcmFormat(encoding: Int, channels: Int, sampleRate: Int = 48_000) = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(channels)
        .setSampleRate(sampleRate)
        .setPcmEncoding(encoding)
        .build()

    private fun sink(handle: (ByteBuffer, Long, Int) -> Boolean): AudioSink = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader,
        arrayOf(AudioSink::class.java),
    ) { _, method, args ->
        if (method.name == "handleBuffer") {
            handle(args!![0] as ByteBuffer, args[1] as Long, args[2] as Int)
        } else {
            null
        }
    } as AudioSink
}
