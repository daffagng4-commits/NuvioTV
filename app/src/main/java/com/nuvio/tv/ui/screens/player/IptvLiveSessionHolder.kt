package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.iptv.XtreamLiveChannel

data class IptvLiveSession(
    val channels: List<XtreamLiveChannel>,
    val currentIndex: Int,
) {
    val currentChannel: XtreamLiveChannel?
        get() = channels.getOrNull(currentIndex)
}

/**
 * Lightweight in-memory holder storing the active IPTV Live channel list ONLY while
 * watching an IPTV Live channel. Always cleared when Player exits.
 */
object IptvLiveSessionHolder {
    @Volatile
    private var session: IptvLiveSession? = null

    fun startSession(channels: List<XtreamLiveChannel>, startIndex: Int) {
        if (channels.isEmpty()) {
            session = null
            return
        }
        val safeIndex = startIndex.coerceIn(0, channels.lastIndex)
        session = IptvLiveSession(channels = channels, currentIndex = safeIndex)
    }

    fun activeSession(): IptvLiveSession? = session

    fun isActive(): Boolean = session != null

    fun canZap(): Boolean = (session?.channels?.size ?: 0) > 1

    fun step(delta: Int): XtreamLiveChannel? {
        val current = session ?: return null
        val size = current.channels.size
        if (size <= 1) return null
        val nextIndex = ((current.currentIndex + delta) % size + size) % size
        session = current.copy(currentIndex = nextIndex)
        return current.channels[nextIndex]
    }

    fun clear() {
        session = null
    }
}
