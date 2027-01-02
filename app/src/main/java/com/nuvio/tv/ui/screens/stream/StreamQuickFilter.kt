package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.Immutable
import com.nuvio.tv.domain.model.Stream

enum class StreamQuickFilter {
    ALL,
    UHD_4K,
    FHD_1080P,
    LIGHT_20MBPS,
}

@Immutable
data class StreamQuickFilterOption(
    val filter: StreamQuickFilter,
    val count: Int,
)

internal object StreamQuickFilterPolicy {
    const val LIGHT_MAX_BITRATE_MBPS = 20.0

    private val FILTER_ORDER = listOf(
        StreamQuickFilter.UHD_4K,
        StreamQuickFilter.FHD_1080P,
        StreamQuickFilter.LIGHT_20MBPS,
    )

    fun matches(
        stream: Stream,
        filter: StreamQuickFilter,
        fallbackRuntimeMinutes: Int? = null,
    ): Boolean {
        if (filter == StreamQuickFilter.ALL) return true
        if (SmartSmoothStreamRanker.isNonVideoCard(stream)) return false
        return when (filter) {
            StreamQuickFilter.ALL -> true
            StreamQuickFilter.UHD_4K ->
                SmartSmoothStreamRanker.detectExplicitResolution(stream) == 2160
            StreamQuickFilter.FHD_1080P ->
                SmartSmoothStreamRanker.detectExplicitResolution(stream) == 1080
            StreamQuickFilter.LIGHT_20MBPS -> {
                val mbps = SmartSmoothStreamRanker.extractBitrateMbps(
                    stream = stream,
                    fallbackRuntimeMinutes = fallbackRuntimeMinutes,
                )
                mbps != null && mbps <= LIGHT_MAX_BITRATE_MBPS
            }
        }
    }

    fun filterStreams(
        streams: List<Stream>,
        filter: StreamQuickFilter,
        fallbackRuntimeMinutes: Int? = null,
    ): List<Stream> {
        if (filter == StreamQuickFilter.ALL) return streams
        return streams.filter { matches(it, filter, fallbackRuntimeMinutes) }
    }

    /**
     * Returns visible quick-filter chips (including ALL) only when there are at least 2 video
     * streams and at least one filter produces a non-empty subset strictly smaller than ALL.
     * Chips with 0 matches are omitted so users never land on an accidental empty list.
     */
    fun computeVisibleOptions(
        streams: List<Stream>,
        fallbackRuntimeMinutes: Int? = null,
    ): List<StreamQuickFilterOption> {
        val videoStreams = streams.filterNot { SmartSmoothStreamRanker.isNonVideoCard(it) }
        val totalVideo = videoStreams.size
        if (totalVideo < 2) return emptyList()

        val matchedFilters = FILTER_ORDER.mapNotNull { filter ->
            val count = videoStreams.count { matches(it, filter, fallbackRuntimeMinutes) }
            if (count > 0) StreamQuickFilterOption(filter = filter, count = count) else null
        }
        val hasDistinctSubset = matchedFilters.any { it.count in 1 until totalVideo }
        if (!hasDistinctSubset) return emptyList()

        return listOf(StreamQuickFilterOption(filter = StreamQuickFilter.ALL, count = totalVideo)) +
            matchedFilters
    }

    fun resolveEffectiveFilter(
        selected: StreamQuickFilter,
        visibleOptions: List<StreamQuickFilterOption>,
    ): StreamQuickFilter {
        if (selected == StreamQuickFilter.ALL) return StreamQuickFilter.ALL
        return if (visibleOptions.any { it.filter == selected && it.count > 0 }) {
            selected
        } else {
            StreamQuickFilter.ALL
        }
    }
}
