package com.nuvio.tv.ui.screens.player.audiosync

import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.AudioSyncFfmpegDecoder
import androidx.media3.decoder.ffmpeg.isFfmpegAudioSyncSafeForMime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncFfmpegSafetyAndThreadTest {

    @Test
    fun blocksTrueHdAndMlpOn32BitProcess() {
        assertFalse(isFfmpegAudioSyncSafeForMime(MimeTypes.AUDIO_TRUEHD, is64BitProcess = false))
        assertFalse(isFfmpegAudioSyncSafeForMime("AUDIO/TRUE-HD", is64BitProcess = false))
        assertFalse(isFfmpegAudioSyncSafeForMime("audio/mlp", is64BitProcess = false))
        assertFalse(isFfmpegAudioSyncSafeForMime("AUDIO/MLP", is64BitProcess = false))
        assertFalse(AudioSyncFfmpegDecoder.isSafeForMime("audio/true-hd", is64BitProcess = false))
        assertFalse(AudioSyncFfmpegDecoder.isSafeForMime("audio/mlp", is64BitProcess = false))
    }

    @Test
    fun allowsTrueHdAndMlpOn64BitAndOtherCodecsOn32Bit() {
        assertTrue(isFfmpegAudioSyncSafeForMime(MimeTypes.AUDIO_TRUEHD, is64BitProcess = true))
        assertTrue(isFfmpegAudioSyncSafeForMime("audio/mlp", is64BitProcess = true))
        assertTrue(isFfmpegAudioSyncSafeForMime("audio/ac3", is64BitProcess = false))
        assertTrue(isFfmpegAudioSyncSafeForMime("audio/eac3", is64BitProcess = false))
        assertTrue(isFfmpegAudioSyncSafeForMime("audio/vnd.dts", is64BitProcess = false))
        assertTrue(isFfmpegAudioSyncSafeForMime("audio/opus", is64BitProcess = false))
        assertTrue(isFfmpegAudioSyncSafeForMime(null, is64BitProcess = false))
    }

    @Test
    fun startAudioSyncThreadCatchesRuntimeExceptionWithoutUncaughtEscape() {
        val bodyExecuted = AtomicBoolean(false)
        val escaped = AtomicReference<Throwable?>(null)
        val previousDefault = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            escaped.set(throwable)
        }
        try {
            val thread = startAudioSyncThread("AudioSyncGuardTest") {
                bodyExecuted.set(true)
                throw RuntimeException("boom")
            }
            thread.join(3_000)
            assertFalse("Audio sync thread should have terminated cleanly", thread.isAlive)
            assertTrue("Expected thread body to execute", bodyExecuted.get())
            assertNull("No uncaught exception should escape startAudioSyncThread", escaped.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousDefault)
        }
    }
}
