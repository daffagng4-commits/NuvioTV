package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.iptv.XtreamLiveChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvLiveSessionHolderTest {

    @After
    fun tearDown() {
        IptvLiveSessionHolder.resetAllForTest()
    }

    @Test
    fun tracksPreviousChannelAcrossStepSwitchAndRecallToggle() {
        val catA = listOf(
            XtreamLiveChannel(1, "CH A1", "10"),
            XtreamLiveChannel(2, "CH A2", "10"),
            XtreamLiveChannel(3, "CH A3", "10"),
        )
        val catB = listOf(
            XtreamLiveChannel(20, "CH B1", "20"),
            XtreamLiveChannel(21, "CH B2", "20"),
        )

        IptvLiveSessionHolder.startSession(catA, 0, categoryId = "10", categoryName = "News")
        assertFalse(IptvLiveSessionHolder.canRecallPrevious())
        assertEquals(1, IptvLiveSessionHolder.lastWatchedChannel()?.streamId)

        // Zap forward A1 -> A2
        val stepped = IptvLiveSessionHolder.step(1)
        assertEquals(2, stepped?.streamId)
        assertEquals(1, IptvLiveSessionHolder.previousChannel()?.streamId)
        assertTrue(IptvLiveSessionHolder.canRecallPrevious())

        // Switch via drawer to another category: A2 -> B2
        IptvLiveSessionHolder.switchToChannel(catB[1], catB, categoryId = "20", categoryName = "Sports")
        assertEquals(21, IptvLiveSessionHolder.activeSession()?.currentChannel?.streamId)
        assertEquals(2, IptvLiveSessionHolder.previousChannel()?.streamId)
        assertEquals("20", IptvLiveSessionHolder.lastWatchedCategoryId())

        // Quick Recall toggles B2 -> A2
        val recalled = IptvLiveSessionHolder.recallPrevious()
        assertEquals(2, recalled?.streamId)
        assertEquals(21, IptvLiveSessionHolder.previousChannel()?.streamId)
        assertEquals("10", IptvLiveSessionHolder.lastWatchedCategoryId())

        // Second Quick Recall toggles back A2 -> B2
        val recalledAgain = IptvLiveSessionHolder.recallPrevious()
        assertEquals(21, recalledAgain?.streamId)
        assertEquals(2, IptvLiveSessionHolder.previousChannel()?.streamId)
    }

    @Test
    fun clearPreservesLastWatchedAndOneShotPendingReturnFocus() {
        val channels = listOf(
            XtreamLiveChannel(10, "RCTI", "1"),
            XtreamLiveChannel(11, "SCTV", "1"),
        )
        IptvLiveSessionHolder.startSession(channels, 0, categoryId = "1", categoryName = "ID")
        IptvLiveSessionHolder.step(1) // now watching SCTV (11)

        IptvLiveSessionHolder.clear()
        assertFalse(IptvLiveSessionHolder.isActive())
        assertEquals(11, IptvLiveSessionHolder.lastWatchedChannel()?.streamId)
        assertEquals("1", IptvLiveSessionHolder.lastWatchedCategoryId())
        assertTrue(IptvLiveSessionHolder.hasPendingReturnFocus())

        assertEquals(11, IptvLiveSessionHolder.consumePendingReturnFocusStreamId())
        assertFalse(IptvLiveSessionHolder.hasPendingReturnFocus())
        assertNull(IptvLiveSessionHolder.consumePendingReturnFocusStreamId())
    }
}
