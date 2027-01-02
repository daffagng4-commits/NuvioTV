package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.iptv.XtreamLiveChannel

data class IptvLiveSession(
    val channels: List<XtreamLiveChannel>,
    val currentIndex: Int,
    val categoryId: String? = null,
    val categoryName: String? = null,
    val previousChannel: XtreamLiveChannel? = null,
    val previousCategoryId: String? = null,
    val previousCategoryName: String? = null,
    val previousChannels: List<XtreamLiveChannel> = emptyList(),
) {
    val currentChannel: XtreamLiveChannel?
        get() = channels.getOrNull(currentIndex)
}

/**
 * Lightweight in-memory holder storing the active IPTV Live channel list while
 * watching an IPTV Live channel, plus minimal last-watched/return-focus state
 * preserved across [clear] so pressing Back returns focus to the exact channel
 * even after zapping, Quick Recall, or In-Player Channel Drawer switches.
 */
object IptvLiveSessionHolder {
    @Volatile
    private var session: IptvLiveSession? = null

    @Volatile
    private var lastWatchedChannel: XtreamLiveChannel? = null

    @Volatile
    private var lastWatchedCategoryId: String? = null

    @Volatile
    private var pendingReturnFocusStreamId: Int? = null

    fun startSession(
        channels: List<XtreamLiveChannel>,
        startIndex: Int,
        categoryId: String? = null,
        categoryName: String? = null,
    ) {
        if (channels.isEmpty()) {
            session = null
            return
        }
        val safeIndex = startIndex.coerceIn(0, channels.lastIndex)
        val current = channels[safeIndex]
        session = IptvLiveSession(
            channels = channels,
            currentIndex = safeIndex,
            categoryId = categoryId,
            categoryName = categoryName,
        )
        lastWatchedChannel = current
        lastWatchedCategoryId = categoryId
        pendingReturnFocusStreamId = current.streamId
    }

    fun activeSession(): IptvLiveSession? = session

    fun isActive(): Boolean = session != null

    fun canZap(): Boolean = (session?.channels?.size ?: 0) > 1

    fun previousChannel(): XtreamLiveChannel? = session?.previousChannel

    fun canRecallPrevious(): Boolean = session?.previousChannel != null

    fun lastWatchedChannel(): XtreamLiveChannel? = lastWatchedChannel

    fun lastWatchedCategoryId(): String? = lastWatchedCategoryId

    fun hasPendingReturnFocus(): Boolean = pendingReturnFocusStreamId != null

    fun consumePendingReturnFocusStreamId(): Int? {
        val value = pendingReturnFocusStreamId
        pendingReturnFocusStreamId = null
        return value
    }

    fun step(delta: Int): XtreamLiveChannel? {
        val current = session ?: return null
        val size = current.channels.size
        if (size <= 1) return null
        val outgoing = current.currentChannel
        val nextIndex = ((current.currentIndex + delta) % size + size) % size
        val next = current.channels[nextIndex]
        session = current.copy(
            currentIndex = nextIndex,
            previousChannel = outgoing ?: current.previousChannel,
            previousCategoryId = if (outgoing != null) current.categoryId else current.previousCategoryId,
            previousCategoryName = if (outgoing != null) current.categoryName else current.previousCategoryName,
            previousChannels = if (outgoing != null) current.channels else current.previousChannels,
        )
        lastWatchedChannel = next
        pendingReturnFocusStreamId = next.streamId
        return next
    }

    fun switchToChannel(
        channel: XtreamLiveChannel,
        updatedChannels: List<XtreamLiveChannel>? = null,
        categoryId: String? = null,
        categoryName: String? = null,
    ): XtreamLiveChannel {
        val current = session
        val outgoing = current?.currentChannel
        val nextList = when {
            !updatedChannels.isNullOrEmpty() -> updatedChannels
            current != null && current.channels.any { it.streamId == channel.streamId } -> current.channels
            else -> listOf(channel)
        }
        val nextIndex = nextList.indexOfFirst { it.streamId == channel.streamId }.coerceAtLeast(0)
        val nextCategoryId = categoryId ?: current?.categoryId
        val nextCategoryName = categoryName ?: current?.categoryName
        val shouldRecordPrevious = outgoing != null && outgoing.streamId != channel.streamId

        session = IptvLiveSession(
            channels = nextList,
            currentIndex = nextIndex,
            categoryId = nextCategoryId,
            categoryName = nextCategoryName,
            previousChannel = if (shouldRecordPrevious) outgoing else current?.previousChannel,
            previousCategoryId = if (shouldRecordPrevious) current?.categoryId else current?.previousCategoryId,
            previousCategoryName = if (shouldRecordPrevious) current?.categoryName else current?.previousCategoryName,
            previousChannels = if (shouldRecordPrevious) current?.channels.orEmpty() else current?.previousChannels.orEmpty(),
        )
        lastWatchedChannel = channel
        lastWatchedCategoryId = nextCategoryId
        pendingReturnFocusStreamId = channel.streamId
        return channel
    }

    fun recallPrevious(): XtreamLiveChannel? {
        val current = session ?: return null
        val target = current.previousChannel ?: return null
        val outgoing = current.currentChannel
        val targetList = when {
            current.previousChannels.isNotEmpty() -> current.previousChannels
            current.channels.any { it.streamId == target.streamId } -> current.channels
            else -> listOf(target)
        }
        val targetIndex = targetList.indexOfFirst { it.streamId == target.streamId }.coerceAtLeast(0)
        val targetCategoryId = current.previousCategoryId ?: current.categoryId
        val targetCategoryName = current.previousCategoryName ?: current.categoryName

        session = IptvLiveSession(
            channels = targetList,
            currentIndex = targetIndex,
            categoryId = targetCategoryId,
            categoryName = targetCategoryName,
            previousChannel = outgoing,
            previousCategoryId = current.categoryId,
            previousCategoryName = current.categoryName,
            previousChannels = current.channels,
        )
        lastWatchedChannel = target
        lastWatchedCategoryId = targetCategoryId
        pendingReturnFocusStreamId = target.streamId
        return target
    }

    /**
     * Clears ONLY the active playback session list while preserving
     * [lastWatchedChannel], [lastWatchedCategoryId], and [pendingReturnFocusStreamId]
     * so IptvLiveScreen can restore D-pad focus to the exact channel on Back.
     */
    fun clear() {
        session = null
    }

    internal fun resetAllForTest() {
        session = null
        lastWatchedChannel = null
        lastWatchedCategoryId = null
        pendingReturnFocusStreamId = null
    }
}
