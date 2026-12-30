package com.nuvio.tv.ui.screens.player.subtranslate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedCueGraceBufferTest {

    private class FakeTimer : EmbeddedCueGraceBuffer.TimerHandle {
        var cancelled = false
        var fireAction: (() -> Unit)? = null

        override fun cancel() {
            cancelled = true
        }

        fun fire() {
            if (!cancelled) fireAction?.invoke()
        }
    }

    @Test
    fun cacheHitReturnsIndonesianImmediatelyWithoutTimer() {
        val buffer = EmbeddedCueGraceBuffer<String>(graceMs = 300L)
        val cache = mapOf("Hello" to "Halo")
        var scheduled = false

        val out = buffer.onIncomingCues(
            cues = listOf("Hello"),
            isReadyForGrace = true,
            extractText = { it },
            lookupCached = { cache[it] },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { _, _ -> scheduled = true; FakeTimer() },
            onRenderCues = {},
        )

        assertEquals(listOf("Halo"), out)
        assertFalse(scheduled)
    }

    @Test
    fun fastTranslationWithin300msRendersIndonesianWithZeroEnglishFlash() {
        val buffer = EmbeddedCueGraceBuffer<String>(graceMs = 300L)
        val cache = mutableMapOf<String, String>()
        val rendered = mutableListOf<List<String>>()
        val timer = FakeTimer()

        val immediate = buffer.onIncomingCues(
            cues = listOf("Good morning"),
            isReadyForGrace = true,
            extractText = { it },
            lookupCached = { cache[it] },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { delayMs, fire ->
                assertEquals(300L, delayMs)
                timer.fireAction = fire
                timer
            },
            onRenderCues = { rendered += it },
        )

        // Withheld during grace window — English NEVER flashed.
        assertTrue(immediate.isEmpty())
        assertTrue(rendered.isEmpty())

        // Translation arrives at 80ms (< 300ms).
        cache["Good morning"] = "Selamat pagi"
        buffer.onTranslationAvailable(
            extractText = { it },
            lookupCached = { cache[it] },
            buildWithText = { _, t -> t },
            onRenderCues = { rendered += it },
        )

        assertTrue(timer.cancelled)
        assertEquals(listOf(listOf("Selamat pagi")), rendered)
        timer.fire()
        assertEquals(1, rendered.size)
    }

    @Test
    fun slowTranslationPast300msFallsBackToEnglishThenUpgradesToIndonesian() {
        val buffer = EmbeddedCueGraceBuffer<String>(graceMs = 300L)
        val cache = mutableMapOf<String, String>()
        val rendered = mutableListOf<List<String>>()
        val timer = FakeTimer()

        buffer.onIncomingCues(
            cues = listOf("Wait for it"),
            isReadyForGrace = true,
            extractText = { it },
            lookupCached = { cache[it] },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { _, fire -> timer.fireAction = fire; timer },
            onRenderCues = { rendered += it },
        )

        // Timer expires at 300ms before translation arrives.
        timer.fire()
        assertEquals(listOf(listOf("Wait for it")), rendered)

        // Translation finishes at 500ms -> upgrades view to Indonesian.
        cache["Wait for it"] = "Tunggu sebentar"
        buffer.onTranslationAvailable(
            extractText = { it },
            lookupCached = { cache[it] },
            buildWithText = { _, t -> t },
            onRenderCues = { rendered += it },
        )
        assertEquals(listOf(listOf("Wait for it"), listOf("Tunggu sebentar")), rendered)
    }

    @Test
    fun newOrEmptyCueBefore300msCancelsOldTimerAndPreventsStaleRender() {
        val buffer = EmbeddedCueGraceBuffer<String>(graceMs = 300L)
        val rendered = mutableListOf<List<String>>()
        val timer = FakeTimer()

        buffer.onIncomingCues(
            cues = listOf("Old line"),
            isReadyForGrace = true,
            extractText = { it },
            lookupCached = { null },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { _, fire -> timer.fireAction = fire; timer },
            onRenderCues = { rendered += it },
        )

        val emptyOut = buffer.onIncomingCues(
            cues = emptyList(),
            isReadyForGrace = true,
            extractText = { it },
            lookupCached = { null },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { _, _ -> FakeTimer() },
            onRenderCues = { rendered += it },
        )

        assertTrue(emptyOut.isEmpty())
        assertTrue(timer.cancelled)
        timer.fire()
        assertTrue(rendered.isEmpty())
    }

    @Test
    fun passesEnglishThroughImmediatelyWhenModelIsNotReady() {
        val buffer = EmbeddedCueGraceBuffer<String>(graceMs = 300L)
        var scheduled = false
        val out = buffer.onIncomingCues(
            cues = listOf("Hello world"),
            isReadyForGrace = false,
            extractText = { it },
            lookupCached = { null },
            buildWithText = { _, t -> t },
            requestTranslation = {},
            scheduleFallback = { _, _ -> scheduled = true; FakeTimer() },
            onRenderCues = {},
        )
        assertEquals(listOf("Hello world"), out)
        assertFalse(scheduled)
    }
}
