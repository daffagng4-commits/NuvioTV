@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.autosync

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CueDecoder
import com.nuvio.tv.ui.screens.player.RewrappableExtractor
import com.nuvio.tv.ui.screens.player.SubtitleSyncCue
import java.io.EOFException
import kotlin.math.max

/** Observes embedded text timestamps while forwarding the extractor output unchanged to Media3. */
internal class AutoSyncExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val sourceKey: String,
) : ExtractorsFactory {
    init {
        EmbeddedSubtitleCueStore.reset(sourceKey)
    }

    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(delegate.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        Array<Extractor>(extractors.size) { index ->
            ObservingExtractor(extractors[index], sourceKey)
        }
}

private class ObservingExtractor(
    private val delegate: Extractor,
    private val sourceKey: String,
) : RewrappableExtractor {
    override val wrappedExtractor: Extractor get() = delegate
    override fun rewrap(inner: Extractor): Extractor = ObservingExtractor(inner, sourceKey)
    override fun sniff(input: ExtractorInput) = delegate.sniff(input)
    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.getSniffFailureDetails()
    override fun init(output: ExtractorOutput) = delegate.init(ObservingExtractorOutput(output, sourceKey))
    override fun read(input: ExtractorInput, seekPosition: PositionHolder) = delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) {
        EmbeddedSubtitleCueStore.beginNewGeneration(
            sourceKey = sourceKey,
            targetTimeMs = timeUs.takeIf { it != C.TIME_UNSET }?.div(1_000L),
        )
        delegate.seek(position, timeUs)
    }

    override fun release() = delegate.release()
    override fun getUnderlyingImplementation(): Extractor = delegate.getUnderlyingImplementation()
}

private class ObservingExtractorOutput(
    private val delegate: ExtractorOutput,
    private val sourceKey: String,
) : ExtractorOutput {
    private val textTracks = mutableMapOf<Int, TrackOutput>()

    override fun track(id: Int, type: Int): TrackOutput {
        val output = delegate.track(id, type)
        return if (type == C.TRACK_TYPE_TEXT) {
            textTracks.getOrPut(id) { ObservingTextTrackOutput(output, sourceKey, id) }
        } else output
    }

    override fun endTracks() = delegate.endTracks()
    override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
}

private class ObservingTextTrackOutput(
    private val delegate: TrackOutput,
    private val sourceKey: String,
    private val trackId: Int,
) : TrackOutput {
    private val cueDecoder = CueDecoder()
    private val imageObserver = LiveImageSubtitleTimestampObserver()
    private var format: Format? = null
    private var buffered = ByteArray(0)
    private var start = 0
    private var end = 0

    override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

    override fun format(format: Format) {
        this.format = format
        delegate.format(format)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
            return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        val bytes = ByteArray(length)
        val read = input.read(bytes, 0, length)
        if (read == C.RESULT_END_OF_INPUT) {
            return if (allowEndOfInput) C.RESULT_END_OF_INPUT else throw EOFException()
        }
        if (read > 0) {
            append(bytes, 0, read)
            delegate.sampleData(ParsableByteArray(bytes, read), read, sampleDataPart)
        }
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) append(data.data, data.position, length)
        delegate.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        observe(timeUs, size, offset)
        delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        start = (end - offset).coerceIn(start, end)
        if (start == end) {
            start = 0
            end = 0
        }
    }

    private fun observe(timeUs: Long, size: Int, offset: Int) {
        if (timeUs == C.TIME_UNSET || size <= 0) return
        val sampleStart = end - offset - size
        val currentFormat = format
        val mime = currentFormat?.sampleMimeType
        if (mime.equals(MimeTypes.APPLICATION_PGS, ignoreCase = true)) {
            val cue = if (sampleStart >= start && sampleStart + size <= end) {
                imageObserver.onPgsSample(timeUs / 1_000L, buffered, sampleStart, size)
            } else {
                imageObserver.onPgsSample(timeUs / 1_000L, ByteArray(0), 0, 0)
            }
            if (cue != null) {
                recordCue(cue, referenceKind = "PGS")
            }
            return
        }
        if (mime.equals(MimeTypes.APPLICATION_VOBSUB, ignoreCase = true)) {
            val cue = imageObserver.onVobSubSample(timeUs / 1_000L)
            if (cue != null) {
                recordCue(cue, referenceKind = "VobSub")
            }
            return
        }
        if (mime == MimeTypes.APPLICATION_MEDIA3_CUES &&
            sampleStart >= start && sampleStart + size <= end
        ) {
            val decoded = runCatching { cueDecoder.decode(timeUs, buffered, sampleStart, size) }.getOrNull()
            if (decoded != null) {
                val startUs = decoded.startTimeUs.takeIf { it != C.TIME_UNSET } ?: timeUs
                val endUs = when {
                    decoded.endTimeUs != C.TIME_UNSET -> decoded.endTimeUs
                    decoded.durationUs != C.TIME_UNSET -> startUs + decoded.durationUs
                    else -> C.TIME_UNSET
                }
                val text = decoded.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
                record(startUs, endUs, text)
                return
            }
        }
        record(timeUs, C.TIME_UNSET, "")
    }

    private fun record(startUs: Long, endUs: Long, text: String) {
        val startMs = startUs / 1_000L
        val endMs = if (endUs == C.TIME_UNSET || endUs <= startUs) startMs + 5_000L else max(startMs + 1, endUs / 1_000L)
        recordCue(
            cue = SubtitleSyncCue(startTimeMs = startMs, endTimeMs = endMs, text = text),
            referenceKind = null,
        )
    }

    private fun recordCue(cue: SubtitleSyncCue, referenceKind: String?) {
        val currentFormat = format
        EmbeddedSubtitleCueStore.record(
            sourceKey = sourceKey,
            trackKey = "media3:$trackId",
            language = currentFormat?.language,
            label = currentFormat?.label,
            selectionFlags = currentFormat?.selectionFlags ?: 0,
            roleFlags = currentFormat?.roleFlags ?: 0,
            cue = cue,
            referenceKind = referenceKind,
        )
    }

    private fun append(data: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val retained = end - start
        val required = retained + length
        if (buffered.size - end < length) {
            buffered.copyInto(buffered, 0, start, end)
            start = 0
            end = retained
            if (buffered.size < required) buffered = buffered.copyOf(max(required, max(buffered.size * 2, 256)))
        }
        data.copyInto(buffered, end, offset, offset + length)
        end += length
    }
}

/**
 * Extracts timestamp-only subtitle intervals from live PGS (`application/pgs`) and VobSub
 * (`application/vobsub`) packets without OCR. Used when MKV Cues do not index image subtitles.
 */
internal class LiveImageSubtitleTimestampObserver {
    private var pendingPgsStartMs: Long? = null
    private var lastVobSubStartMs: Long = Long.MIN_VALUE

    fun onPgsSample(timeMs: Long, data: ByteArray, offset: Int, size: Int): SubtitleSyncCue? {
        if (timeMs < 0L) return null
        val pcsObjectCount = readPgsPcsObjectCount(data, offset, size)
        if (pcsObjectCount != null) {
            return if (pcsObjectCount == 0) {
                val startMs = pendingPgsStartMs ?: return null
                pendingPgsStartMs = null
                if (timeMs > startMs) {
                    val endMs = minOf(timeMs, startMs + MAX_LIVE_IMAGE_CUE_DURATION_MS)
                    SubtitleSyncCue(startTimeMs = startMs, endTimeMs = endMs, text = "")
                } else {
                    null
                }
            } else {
                val previous = pendingPgsStartMs
                pendingPgsStartMs = timeMs
                if (previous != null && timeMs > previous) {
                    val endMs = minOf(timeMs, previous + DEFAULT_LIVE_IMAGE_CUE_DURATION_MS)
                    SubtitleSyncCue(startTimeMs = previous, endTimeMs = endMs, text = "")
                } else {
                    null
                }
            }
        }

        // Conservative display/clear alternation when container strips PCS headers.
        val previous = pendingPgsStartMs
        return if (previous == null) {
            pendingPgsStartMs = timeMs
            null
        } else {
            val delta = timeMs - previous
            if (delta in 150L..MAX_LIVE_IMAGE_CUE_DURATION_MS) {
                pendingPgsStartMs = null
                SubtitleSyncCue(startTimeMs = previous, endTimeMs = timeMs, text = "")
            } else {
                pendingPgsStartMs = timeMs
                if (delta > MAX_LIVE_IMAGE_CUE_DURATION_MS) {
                    SubtitleSyncCue(
                        startTimeMs = previous,
                        endTimeMs = previous + DEFAULT_LIVE_IMAGE_CUE_DURATION_MS,
                        text = "",
                    )
                } else {
                    null
                }
            }
        }
    }

    fun onVobSubSample(timeMs: Long): SubtitleSyncCue? {
        if (timeMs < 0L || timeMs <= lastVobSubStartMs) return null
        lastVobSubStartMs = timeMs
        return SubtitleSyncCue(
            startTimeMs = timeMs,
            endTimeMs = timeMs + DEFAULT_VOBSUB_LIVE_DURATION_MS,
            text = "",
        )
    }

    fun reset() {
        pendingPgsStartMs = null
        lastVobSubStartMs = Long.MIN_VALUE
    }

    private fun readPgsPcsObjectCount(data: ByteArray, offset: Int, size: Int): Int? {
        if (size <= 0 || offset < 0 || offset + size > data.size) return null
        var pos = offset
        val limit = offset + size
        while (pos + 3 <= limit) {
            val segmentType = data[pos].toInt() and 0xFF
            val segLength = ((data[pos + 1].toInt() and 0xFF) shl 8) or (data[pos + 2].toInt() and 0xFF)
            val payloadStart = pos + 3
            val payloadEnd = payloadStart + segLength
            if (payloadEnd > limit) break
            if (segmentType == PGS_SEGMENT_PCS && segLength >= 11) {
                return data[payloadStart + 10].toInt() and 0xFF
            }
            pos = payloadEnd
        }
        return null
    }

    companion object {
        private const val PGS_SEGMENT_PCS = 0x16
        private const val DEFAULT_LIVE_IMAGE_CUE_DURATION_MS = 4_000L
        private const val MAX_LIVE_IMAGE_CUE_DURATION_MS = 12_000L
        private const val DEFAULT_VOBSUB_LIVE_DURATION_MS = 4_000L
    }
}

