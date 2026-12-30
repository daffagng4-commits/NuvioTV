package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Stream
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
}
