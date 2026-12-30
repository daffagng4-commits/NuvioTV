package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.DeviceCapabilityProfile
import com.nuvio.tv.ui.screens.stream.SessionBadStreamBlacklistStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamAutoFailoverPolicyTest {

    private fun httpStream(
        name: String,
        url: String,
        addonName: String = "AIOStreams",
    ) = Stream(
        name = name,
        title = name,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = addonName,
        addonLogo = null,
    )

    private fun nonVideoCard(name: String) = Stream(
        name = name,
        title = name,
        description = "Status Film info card",
        url = null,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Status Film",
        addonLogo = null,
    )

    @Test
    fun selectsNextCandidatesUpToMaxThreeAttemptsAndSkipsInvalidOrFailed() {
        val session = StreamAutoFailoverSession()
        val infoCard = nonVideoCard("Status Info")
        val externalCard = httpStream("External", "https://example.com/page").copy(
            url = null,
            externalUrl = "https://example.com/page",
        )
        val s1 = httpStream("S1", "https://cdn.example.com/1.mkv")
        val s2 = httpStream("S2", "https://cdn.example.com/2.mkv")
        val s3 = httpStream("S3", "https://cdn.example.com/3.mkv")
        val s4 = httpStream("S4", "https://cdn.example.com/4.mkv")
        val s5 = httpStream("S5", "https://cdn.example.com/5.mkv")
        val list = listOf(infoCard, externalCard, s1, s2, s3, s4, s5)

        session.startForStream(s1.url)
        val first = session.selectNextCandidate(true, false, list, s1.url)
        assertEquals("S2", first?.name)
        val second = session.selectNextCandidate(true, false, list, s2.url)
        assertEquals("S3", second?.name)
        val third = session.selectNextCandidate(true, false, list, s3.url)
        assertEquals("S4", third?.name)

        val fourth = session.selectNextCandidate(true, false, list, s4.url)
        assertNull("Must stop after max 3 failover attempts", fourth)
        assertEquals(3, session.currentAttemptsUsed)
    }

    @Test
    fun returnsNullWhenDisabledOrAfterFirstFrameOrManualCancel() {
        val candidates = listOf(
            httpStream("S1", "https://cdn.example.com/1.mkv"),
            httpStream("S2", "https://cdn.example.com/2.mkv"),
        )
        val session = StreamAutoFailoverSession()
        session.startForStream(candidates[0].url)

        assertNull(session.selectNextCandidate(enabled = false, hasRenderedFirstFrame = false, candidates))
        assertNull(session.selectNextCandidate(enabled = true, hasRenderedFirstFrame = true, candidates))

        session.onPlaybackStartedNormally()
        assertNull(session.selectNextCandidate(enabled = true, hasRenderedFirstFrame = false, candidates))

        session.startForStream(candidates[0].url)
        assertNotNull(session.selectNextCandidate(enabled = true, hasRenderedFirstFrame = false, candidates))

        session.startForStream(candidates[0].url)
        session.onUserCancelledOrSwitchedManually()
        assertNull(session.selectNextCandidate(enabled = true, hasRenderedFirstFrame = false, candidates))
    }

    @Test
    fun initialBufferTimeoutBoundaryChecks10Seconds() {
        assertFalse(
            StreamAutoFailoverPolicy.shouldTriggerInitialBufferFailover(
                enabled = true,
                hasRenderedFirstFrame = false,
                isBuffering = true,
                bufferingElapsedMs = 9_999L,
                isReleasing = false,
                isPausedByUser = false,
                hasFatalError = false,
            ),
        )
        assertTrue(
            StreamAutoFailoverPolicy.shouldTriggerInitialBufferFailover(
                enabled = true,
                hasRenderedFirstFrame = false,
                isBuffering = true,
                bufferingElapsedMs = 10_000L,
                isReleasing = false,
                isPausedByUser = false,
                hasFatalError = false,
            ),
        )
        assertFalse(
            StreamAutoFailoverPolicy.shouldTriggerInitialBufferFailover(
                enabled = true,
                hasRenderedFirstFrame = true,
                isBuffering = true,
                bufferingElapsedMs = 20_000L,
                isReleasing = false,
                isPausedByUser = false,
                hasFatalError = false,
            ),
        )
        assertFalse(
            StreamAutoFailoverPolicy.shouldTriggerInitialBufferFailover(
                enabled = false,
                hasRenderedFirstFrame = false,
                isBuffering = true,
                bufferingElapsedMs = 20_000L,
                isReleasing = false,
                isPausedByUser = false,
                hasFatalError = false,
            ),
        )
    }

    @Test
    fun skipsBlacklistedCandidatesDuringFailover() {
        val blacklist = SessionBadStreamBlacklistStore()
        val s1 = httpStream("S1", "https://cdn.example.com/1.mkv")
        val s2 = httpStream("S2", "https://cdn.example.com/2.mkv")
        val s3 = httpStream("S3", "https://cdn.example.com/3.mkv")
        blacklist.markBad(s2, "http_404")

        val session = StreamAutoFailoverSession()
        session.startForStream(s1.url)
        val picked = session.selectNextCandidate(
            enabled = true,
            hasRenderedFirstFrame = false,
            candidates = listOf(s1, s2, s3),
            currentUrl = s1.url,
            blacklist = blacklist,
        )
        assertEquals("S3", picked?.name)
    }

    @Test
    fun errorOverlayAutoSwitchBlacklistsFailedAndFollowsModeRankingUntilExhausted() {
        val device = DeviceCapabilityProfile(
            maxDisplayHeight = 2160,
            maxHwVideoHeight = 2160,
            supportsHdr10 = true,
            supportsDolbyVision = true,
            hasHwAv1 = true,
            hasHwHevc10Bit = true,
        )
        val highRemux = httpStream("4K REMUX 70 Mbps", "https://cdn.example.com/remux.mkv")
        val safe1080 = httpStream("1080p WEB-DL 10 Mbps", "https://cdn.example.com/1080.mkv")
        val safe720 = httpStream("720p WEB-DL 5 Mbps", "https://cdn.example.com/720.mkv")
        val candidates = listOf(highRemux, safe1080, safe720)

        // Easy Mode: skips 70 Mbps REMUX and picks 1080p 10 Mbps first, then 720p 5 Mbps, then null
        val easyBlacklist = SessionBadStreamBlacklistStore()
        assertTrue(
            ErrorOverlaySourceActionsPolicy.hasRemainingAutoSwitchCandidate(
                candidates = candidates,
                currentUrl = highRemux.url,
                currentInfoHash = null,
                currentFileIdx = null,
                blacklist = easyBlacklist,
                easyModeEnabled = true,
                device = device,
            ),
        )
        val firstEasy = ErrorOverlaySourceActionsPolicy.selectNextSourceForManualAutoSwitch(
            candidates = candidates,
            currentUrl = highRemux.url,
            currentInfoHash = null,
            currentFileIdx = null,
            blacklist = easyBlacklist,
            easyModeEnabled = true,
            device = device,
        )
        assertEquals("1080p WEB-DL 10 Mbps", firstEasy?.name)
        assertTrue(easyBlacklist.isBlacklisted(highRemux))

        val secondEasy = ErrorOverlaySourceActionsPolicy.selectNextSourceForManualAutoSwitch(
            candidates = candidates,
            currentUrl = safe1080.url,
            currentInfoHash = null,
            currentFileIdx = null,
            blacklist = easyBlacklist,
            easyModeEnabled = true,
            device = device,
        )
        assertEquals("720p WEB-DL 5 Mbps", secondEasy?.name)

        val thirdEasy = ErrorOverlaySourceActionsPolicy.selectNextSourceForManualAutoSwitch(
            candidates = candidates,
            currentUrl = safe720.url,
            currentInfoHash = null,
            currentFileIdx = null,
            blacklist = easyBlacklist,
            easyModeEnabled = true,
            device = device,
        )
        assertNull(thirdEasy)
        assertFalse(
            ErrorOverlaySourceActionsPolicy.hasRemainingAutoSwitchCandidate(
                candidates = candidates,
                currentUrl = safe720.url,
                currentInfoHash = null,
                currentFileIdx = null,
                blacklist = easyBlacklist,
                easyModeEnabled = true,
                device = device,
            ),
        )

        // Mode Ori: follows original order skipping blacklisted stream
        val oriBlacklist = SessionBadStreamBlacklistStore()
        val firstOri = ErrorOverlaySourceActionsPolicy.selectNextSourceForManualAutoSwitch(
            candidates = candidates,
            currentUrl = safe1080.url,
            currentInfoHash = null,
            currentFileIdx = null,
            blacklist = oriBlacklist,
            easyModeEnabled = false,
            device = device,
        )
        assertEquals("4K REMUX 70 Mbps", firstOri?.name)
        assertTrue(oriBlacklist.isBlacklisted(safe1080))
    }
}
