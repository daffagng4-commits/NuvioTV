package com.nuvio.tv.ui.screens.player

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesPlaybackSpeedStoreTest {

    @Test
    fun episodicDetectionDistinguishesSeriesFromMoviesAndLive() {
        assertTrue(SeriesPlaybackSpeedStore.isEpisodicPlayback("series", 1, 1))
        assertTrue(SeriesPlaybackSpeedStore.isEpisodicPlayback("anime", null, null))
        assertTrue(SeriesPlaybackSpeedStore.isEpisodicPlayback(null, 2, 5))
        assertFalse(SeriesPlaybackSpeedStore.isEpisodicPlayback("movie", null, null))
        assertFalse(SeriesPlaybackSpeedStore.isEpisodicPlayback("movie", 1, 1))
        assertFalse(SeriesPlaybackSpeedStore.isEpisodicPlayback("channel", null, null))
    }

    @Test
    fun normalizeSeriesIdStripsEpisodeSuffixOnly() {
        assertEquals("tt0903747", SeriesPlaybackSpeedStore.normalizeSeriesId("tt0903747:1:2"))
        assertEquals("tmdb:1396", SeriesPlaybackSpeedStore.normalizeSeriesId("tmdb:1396"))
        assertEquals("tmdb:1396", SeriesPlaybackSpeedStore.normalizeSeriesId("tmdb:1396:2:5"))
        assertNull(SeriesPlaybackSpeedStore.normalizeSeriesId("   "))
        assertNull(SeriesPlaybackSpeedStore.normalizeSeriesId(null))
    }

    @Test
    fun saveRestoreClearAndLruEvictionWorkCorrectly() {
        val store = SeriesPlaybackSpeedStore(InMemorySharedPreferences())
        store.saveSpeed("tt0903747:1:1", 1.25f)
        assertEquals(1.25f, store.loadSpeed("tt0903747:1:2") ?: -1f, 0.001f)

        // Setting back to 1.0x clears override.
        store.saveSpeed("tt0903747:1:3", 1.0f)
        assertNull(store.loadSpeed("tt0903747:1:4"))

        // Populate 101 entries and verify LRU evicts the oldest unaccessed key.
        store.saveSpeed("series_0", 1.5f)
        for (i in 1..100) {
            store.saveSpeed("series_$i", 1.15f)
        }
        assertEquals(SeriesPlaybackSpeedStore.MAX_ENTRIES, store.entryCount())
        assertNull(store.loadSpeed("series_0"))
        assertEquals(1.15f, store.loadSpeed("series_1") ?: -1f, 0.001f)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class EditorImpl(private val target: MutableMap<String, Any?>) : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (cleared) target.clear()
                pending.forEach { (k, v) -> if (v == null) target.remove(k) else target[k] = v }
            }
        }
    }
}
