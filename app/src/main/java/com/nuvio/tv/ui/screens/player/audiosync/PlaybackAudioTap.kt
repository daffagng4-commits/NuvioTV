@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.audiosync

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/** Receives the player's own decoded audio (mono) as it passes through the audio processor chain. */
internal interface PlaybackPcmListener {
    /** Cheap check made per buffer; [mediaTimeUs] is where the buffer starts on the media timeline. */
    fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean

    /** [mono] is only valid during the call. */
    fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long)
}

/**
 * Fallback audio source as a Media3 [AudioProcessor]: listens to decoded PCM just before it
 * reaches AudioTrack without modifying samples or altering passthrough / Bluetooth capabilities.
 *
 * When [AudioSyncSettings.fallbackEnabled] is `false`, no [PlaybackPcmListener] is attached, or
 * the format is non-PCM (e.g. AC3/EAC3/Atmos/DTS/TrueHD passthrough), [onConfigure] returns
 * [AudioProcessor.AudioFormat.NOT_SET] and [isActive] is `false`, making it a zero-copy no-op.
 */
internal class PlaybackAudioTap(
    private val enabledProvider: () -> Boolean = { AudioSyncSettings.fallbackEnabled.value },
) : BaseAudioProcessor() {
    @Volatile
    private var listener: PlaybackPcmListener? = null

    private val pcmClock = PcmTimestampTracker()
    private val pendingAnchorTimeUs = AtomicLong(C.TIME_UNSET)

    @Volatile
    private var lastObservedPlayheadUs: Long = C.TIME_UNSET

    @Volatile
    private var lastReportedAnchorTimeUs: Long = C.TIME_UNSET

    private var configuredFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var mono = FloatArray(0)

    fun setListener(listener: PlaybackPcmListener?) {
        this.listener = listener
        if (listener == null) {
            clearAnchors()
        }
    }

    fun isTapEnabled(): Boolean = enabledProvider() && listener != null

    /**
     * Supplies playhead progress from the main thread without feeding continuous AudioTrack buffer
     * lag back into [pcmClock]. Only the first call after start/flush/reset or a seek jump posts a
     * fresh timestamp anchor; intermediate buffers advance monotonically by PCM frame count.
     */
    fun onPlayheadPositionMs(positionMs: Long) {
        if (!isTapEnabled()) return
        val positionUs = positionMs.coerceAtLeast(0L) * 1_000L
        val previous = lastObservedPlayheadUs
        val needsAnchor = previous == C.TIME_UNSET ||
            positionUs < previous - SEEK_BACK_THRESHOLD_US ||
            positionUs > previous + SEEK_FORWARD_THRESHOLD_US
        lastObservedPlayheadUs = positionUs
        if (needsAnchor) {
            pendingAnchorTimeUs.set(positionUs)
        }
    }

    override fun isActive(): Boolean = super.isActive() && isTapEnabled()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!isTapEnabled()) {
            configuredFormat = AudioProcessor.AudioFormat.NOT_SET
            return AudioProcessor.AudioFormat.NOT_SET
        }
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supportedEncoding || inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            configuredFormat = AudioProcessor.AudioFormat.NOT_SET
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat != configuredFormat) {
            pcmClock.reset()
            lastReportedAnchorTimeUs = C.TIME_UNSET
            configuredFormat = inputAudioFormat
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (isTapEnabled()) {
            val anchor = pendingAnchorTimeUs.getAndSet(C.TIME_UNSET)
            if (anchor != C.TIME_UNSET) {
                lastReportedAnchorTimeUs = anchor
            }
            val reportedTimeUs = lastReportedAnchorTimeUs
            val format = inputAudioFormat
            if (reportedTimeUs != C.TIME_UNSET && format != AudioProcessor.AudioFormat.NOT_SET) {
                try {
                    tapBuffer(
                        buffer = inputBuffer,
                        sampleRate = format.sampleRate,
                        channelCount = format.channelCount,
                        encoding = format.encoding,
                        reportedMediaTimeUs = reportedTimeUs,
                    )
                } catch (_: Throwable) {
                    // Never let sync analysis disturb playback.
                }
            }
        }
        val outputBuffer = replaceOutputBuffer(inputBuffer.remaining())
        outputBuffer.put(inputBuffer)
        outputBuffer.flip()
    }

    /**
     * Reads [buffer] via a duplicate view (never mutating caller position/limit/order), resolves
     * continuous timestamps with [pcmClock], downmixes to mono favouring centre, and notifies the
     * listener when [PlaybackPcmListener.wantsPlaybackPcm] returns `true`.
     */
    internal fun tapBuffer(
        buffer: ByteBuffer,
        sampleRate: Int,
        channelCount: Int,
        encoding: Int,
        reportedMediaTimeUs: Long,
    ) {
        val currentListener = listener ?: return
        if (!enabledProvider()) return
        val isFloat = when (encoding) {
            C.ENCODING_PCM_FLOAT -> true
            C.ENCODING_PCM_16BIT -> false
            else -> return
        }
        if (channelCount <= 0 || sampleRate <= 0) return
        val bytesPerSample = if (isFloat) 4 else 2
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val frames = data.remaining() / (bytesPerSample * channelCount)
        if (frames <= 0) return
        val mediaTimeUs = pcmClock.resolve(reportedMediaTimeUs, frames, sampleRate)
        val durationUs = frames * 1_000_000L / sampleRate
        if (!currentListener.wantsPlaybackPcm(mediaTimeUs, durationUs)) return
        if (mono.size < frames) mono = FloatArray(frames)
        PcmDownmix.toMono(
            buffer = data,
            startByte = data.position(),
            frames = frames,
            channels = channelCount,
            isFloat = isFloat,
            centerIndex = if (channelCount >= 3) 2 else -1,
            out = mono,
        )
        currentListener.onPlaybackPcm(mono, frames, sampleRate, mediaTimeUs)
    }

    override fun onFlush() {
        pcmClock.reset()
        clearAnchors()
    }

    override fun onReset() {
        pcmClock.reset()
        clearAnchors()
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
        mono = FloatArray(0)
    }

    private fun clearAnchors() {
        pendingAnchorTimeUs.set(C.TIME_UNSET)
        lastObservedPlayheadUs = C.TIME_UNSET
        lastReportedAnchorTimeUs = C.TIME_UNSET
    }

    private companion object {
        const val SEEK_BACK_THRESHOLD_US = 2_000_000L
        const val SEEK_FORWARD_THRESHOLD_US = 3_000_000L
    }
}

/** Mono downmix that favours the centre channel, where film dialogue normally lives. */
internal object PcmDownmix {
    private const val CENTER_WEIGHT = 0.7f
    private const val SIDE_WEIGHT = 0.15f

    fun toMono(
        buffer: ByteBuffer,
        startByte: Int,
        frames: Int,
        channels: Int,
        isFloat: Boolean,
        centerIndex: Int,
        out: FloatArray,
    ) {
        val bytesPerSample = if (isFloat) 4 else 2
        for (frame in 0 until frames) {
            val base = startByte + frame * channels * bytesPerSample
            if (centerIndex in 0 until channels && channels >= 3) {
                val left = sample(buffer, base, isFloat)
                val right = sample(buffer, base + bytesPerSample, isFloat)
                val center = sample(buffer, base + centerIndex * bytesPerSample, isFloat)
                out[frame] = CENTER_WEIGHT * center + SIDE_WEIGHT * (left + right)
            } else {
                var sum = 0f
                for (c in 0 until channels) sum += sample(buffer, base + c * bytesPerSample, isFloat)
                out[frame] = sum / channels
            }
        }
    }

    private fun sample(buffer: ByteBuffer, byteIndex: Int, isFloat: Boolean): Float =
        if (isFloat) buffer.getFloat(byteIndex) else buffer.getShort(byteIndex) / 32_768f
}
