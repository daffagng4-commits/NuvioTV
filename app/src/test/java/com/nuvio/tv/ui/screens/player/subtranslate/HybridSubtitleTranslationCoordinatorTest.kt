package com.nuvio.tv.ui.screens.player.subtranslate

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HybridSubtitleTranslationCoordinatorTest {

    private class FakeTranslator(
        override val engineKind: TranslateEngineKind,
        private val handler: (List<Pair<Int, String>>) -> BatchTranslateResult,
    ) : SubtitleBatchTranslator {
        val calls = mutableListOf<List<Pair<Int, String>>>()

        override suspend fun translateBatch(
            sourceLanguage: String?,
            items: List<Pair<Int, String>>,
        ): BatchTranslateResult {
            calls += items
            return handler(items)
        }
    }

    @Test
    fun policyAndMarkupPreserverWorkAccurately() {
        assertTrue(SubtitleTranslatePolicy.isIndonesianLanguage("id"))
        assertTrue(SubtitleTranslatePolicy.isIndonesianLanguage("ind"))
        assertTrue(SubtitleTranslatePolicy.isIndonesianLanguage("in-ID"))
        assertFalse(SubtitleTranslatePolicy.isIndonesianLanguage("en"))

        assertTrue(
            SubtitleTranslatePolicy.shouldAutoTranslate(
                autoTranslateSettingOn = true,
                resolvedUserPreferredLang = "id",
                activeTrackLang = "en",
                isImageSubtitle = false,
            ),
        )
        assertFalse(
            SubtitleTranslatePolicy.shouldAutoTranslate(
                autoTranslateSettingOn = true,
                resolvedUserPreferredLang = "id",
                activeTrackLang = "id",
                isImageSubtitle = false,
            ),
        )
        assertFalse(
            SubtitleTranslatePolicy.shouldAutoTranslate(
                autoTranslateSettingOn = true,
                resolvedUserPreferredLang = "id",
                activeTrackLang = "en",
                isImageSubtitle = true,
            ),
        )
        assertFalse(
            SubtitleTranslatePolicy.shouldAutoTranslate(
                autoTranslateSettingOn = false,
                resolvedUserPreferredLang = "id",
                activeTrackLang = "en",
                isImageSubtitle = false,
            ),
        )

        val protected = SubtitleMarkupPreserver.protect("{\\an8}<i>Hello</i>")
        assertEquals("[[T0]][[T1]]Hello[[T2]]", protected.plainText)
        val restored = SubtitleMarkupPreserver.restore("[ [ T 0 ] ][[ T1 ]]Halo[[T2]]", protected.tokens)
        assertEquals("{\\an8}<i>Halo</i>", restored)
    }

    @Test
    fun skipsIndonesianSubtitleCompletely() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mlKit = FakeTranslator(TranslateEngineKind.ML_KIT) {
            BatchTranslateResult.Success(it.toMap(), TranslateEngineKind.ML_KIT)
        }
        val coordinator = HybridSubtitleTranslationCoordinator(
            geminiTranslator = null,
            mlKitTranslator = mlKit,
            hasGeminiKey = { false },
            ioDispatcher = dispatcher,
            onStatusChanged = {},
        )
        coordinator.startWindowedSession(
            scope = this,
            subtitleKey = "sub-id",
            sourceLanguage = "ind",
            cues = listOf(SubtitleTranslateCue(0, 1_000L, "Sudah bahasa Indonesia")),
            initialPositionMs = 0L,
        )
        advanceUntilIdle()
        assertTrue(mlKit.calls.isEmpty())
        assertNull(coordinator.lookup("sub-id", "Sudah bahasa Indonesia"))
    }

    @Test
    fun prioritizesWindowAroundPositionAndCacheSurvivesTimestampChanges() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mlKit = FakeTranslator(TranslateEngineKind.ML_KIT) { items ->
            BatchTranslateResult.Success(
                items.associate { (id, text) -> id to "ID:$text" },
                TranslateEngineKind.ML_KIT,
            )
        }
        val coordinator = HybridSubtitleTranslationCoordinator(
            geminiTranslator = null,
            mlKitTranslator = mlKit,
            hasGeminiKey = { false },
            batchSize = 2,
            ioDispatcher = dispatcher,
            onStatusChanged = {},
        )
        val cues = listOf(
            SubtitleTranslateCue(0, 1_000L, "Early line"),
            SubtitleTranslateCue(1, 300_000L, "Seek window line 1"),
            SubtitleTranslateCue(2, 310_000L, "Seek window line 2"),
            SubtitleTranslateCue(3, 900_000L, "Late line"),
        )
        coordinator.startWindowedSession(
            scope = this,
            subtitleKey = "sub-en",
            sourceLanguage = "en",
            cues = cues,
            initialPositionMs = 300_000L,
        )
        advanceUntilIdle()

        assertEquals(listOf(1, 2), mlKit.calls.first().map { it.first })
        // Lookup is keyed only by (subtitleKey, normalizedSourceText), immune to timestamp shifts.
        assertEquals("ID:Seek window line 1", coordinator.lookup("sub-en", "  Seek window line 1\r\n"))
        assertEquals("ID:Early line", coordinator.lookup("sub-en", "Early line"))
    }

    @Test
    fun fallsBackToMlKitOnRateLimitAndRespectsCooldown() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var fakeTime = 1_000L
        val gemini = FakeTranslator(TranslateEngineKind.GEMINI) {
            BatchTranslateResult.RateLimited(retryAfterMs = 60_000L, detail = "429")
        }
        val mlKit = FakeTranslator(TranslateEngineKind.ML_KIT) { items ->
            BatchTranslateResult.Success(
                items.associate { (id, text) -> id to "ML:$text" },
                TranslateEngineKind.ML_KIT,
            )
        }
        val statuses = mutableListOf<SubtitleTranslateUiSnapshot?>()
        val coordinator = HybridSubtitleTranslationCoordinator(
            geminiTranslator = gemini,
            mlKitTranslator = mlKit,
            hasGeminiKey = { true },
            nowMs = { fakeTime },
            batchSize = 1,
            ioDispatcher = dispatcher,
            onStatusChanged = { statuses += it },
        )

        coordinator.startWindowedSession(
            scope = this,
            subtitleKey = "sub-en",
            sourceLanguage = "en",
            cues = listOf(
                SubtitleTranslateCue(0, 1_000L, "One"),
                SubtitleTranslateCue(1, 2_000L, "Two"),
            ),
            initialPositionMs = 0L,
        )
        advanceUntilIdle()

        // First batch hits Gemini 429 and falls back to ML Kit; second batch stays in cooldown on ML Kit.
        assertEquals(1, gemini.calls.size)
        assertEquals(2, mlKit.calls.size)
        assertEquals("ML:One", coordinator.lookup("sub-en", "One"))
        assertEquals("ML:Two", coordinator.lookup("sub-en", "Two"))
        assertTrue(statuses.any { it?.state is SubtitleTranslateState.FallbackToMlKit })
    }

    @Test
    fun translateLiveTextPublishesActiveLiveWithLineCount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mlKit = FakeTranslator(TranslateEngineKind.ML_KIT) { items ->
            BatchTranslateResult.Success(
                items.associate { (id, text) -> id to "ID:$text" },
                TranslateEngineKind.ML_KIT,
            )
        }
        val statuses = mutableListOf<SubtitleTranslateUiSnapshot?>()
        val coordinator = HybridSubtitleTranslationCoordinator(
            geminiTranslator = null,
            mlKitTranslator = mlKit,
            hasGeminiKey = { false },
            ioDispatcher = dispatcher,
            onStatusChanged = { statuses += it },
        )

        coordinator.translateLiveText(this, "emb-en", "en", "First line")
        advanceUntilIdle()
        coordinator.translateLiveText(this, "emb-en", "en", "Second line")
        advanceUntilIdle()

        val liveStates = statuses.mapNotNull { it?.state as? SubtitleTranslateState.ActiveLive }
        assertEquals(2, liveStates.size)
        assertEquals(1, liveStates[0].translatedLines)
        assertEquals(2, liveStates[1].translatedLines)
        assertEquals(TranslateEngineKind.ML_KIT, liveStates[1].engine)
    }

    @Test
    fun windowedSidecarReportsProgressPercentageAndActiveAtCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mlKit = FakeTranslator(TranslateEngineKind.ML_KIT) { items ->
            BatchTranslateResult.Success(
                items.associate { (id, text) -> id to "ID:$text" },
                TranslateEngineKind.ML_KIT,
            )
        }
        val statuses = mutableListOf<SubtitleTranslateUiSnapshot?>()
        val coordinator = HybridSubtitleTranslationCoordinator(
            geminiTranslator = null,
            mlKitTranslator = mlKit,
            hasGeminiKey = { false },
            batchSize = 1,
            ioDispatcher = dispatcher,
            onStatusChanged = { statuses += it },
        )

        coordinator.startWindowedSession(
            scope = this,
            subtitleKey = "sidecar-en",
            sourceLanguage = "en",
            cues = listOf(
                SubtitleTranslateCue(0, 1_000L, "Line one"),
                SubtitleTranslateCue(1, 2_000L, "Line two"),
            ),
            initialPositionMs = 0L,
        )
        advanceUntilIdle()

        assertTrue(statuses.any { (it?.state as? SubtitleTranslateState.Translating)?.progressPct == 50 })
        val last = statuses.lastOrNull()?.state as? SubtitleTranslateState.Active
        assertEquals(2, last?.translatedCount)
        assertEquals(2, last?.totalCount)
    }
}
