package com.nuvio.tv.core.iptv

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamChannelPreferencesStoreTest {

    @Test
    fun recentChannelsDeduplicatesOrdersNewestFirstAndCapsAt15WithoutCredentials() {
        val prefs = InMemorySharedPreferences()
        val store = XtreamChannelPreferencesStore(prefs)

        for (i in 1..18) {
            store.recordRecent(XtreamLiveChannel(streamId = i, name = "Channel $i", categoryId = "cat1", streamIcon = "http://img/$i.png"))
        }
        val list = store.recentChannels.value
        assertEquals(XtreamChannelPreferencesStore.MAX_RECENT_CHANNELS, list.size)
        assertEquals(18, list.first().streamId)
        assertEquals(4, list.last().streamId)

        // Re-playing an existing channel moves it to front without duplicating
        store.recordRecent(XtreamLiveChannel(streamId = 10, name = "Channel 10", categoryId = "cat1"))
        val afterReplay = store.recentChannels.value
        assertEquals(XtreamChannelPreferencesStore.MAX_RECENT_CHANNELS, afterReplay.size)
        assertEquals(10, afterReplay.first().streamId)
        assertEquals(1, afterReplay.count { it.streamId == 10 })

        // Raw persisted JSON contains zero credential fields
        val rawJson = prefs.dumpRawString().lowercase()
        assertFalse(rawJson.contains("password"))
        assertFalse(rawJson.contains("username"))
        assertFalse(rawJson.contains("serverurl"))
        assertFalse(rawJson.contains("playbackurl"))
    }

    @Test
    fun togglesHiddenCategoriesCleanly() {
        val prefs = InMemorySharedPreferences()
        val store = XtreamChannelPreferencesStore(prefs)

        assertFalse(store.isCategoryHidden("99"))
        assertTrue(store.toggleHideCategory("99"))
        assertTrue(store.isCategoryHidden("99"))
        assertFalse(store.toggleHideCategory("99"))
        assertFalse(store.isCategoryHidden("99"))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        fun dumpRawString(): String = data.entries.joinToString("\n") { "${it.key}=${it.value}" }

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = InMemoryEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            listener?.let { listeners.add(it) }
        }
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            listener?.let { listeners.remove(it) }
        }

        private inner class InMemoryEditor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { key?.let { pending[it] = value } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                key?.let { pending[it] = values?.toSet() }
            }
            override fun putInt(key: String?, value: Int) = apply { key?.let { pending[it] = value } }
            override fun putLong(key: String?, value: Long) = apply { key?.let { pending[it] = value } }
            override fun putFloat(key: String?, value: Float) = apply { key?.let { pending[it] = value } }
            override fun putBoolean(key: String?, value: Boolean) = apply { key?.let { pending[it] = value } }
            override fun remove(key: String?) = apply { key?.let { removals.add(it) } }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                val changedKeys = mutableSetOf<String>()
                if (clearAll) {
                    changedKeys.addAll(data.keys)
                    data.clear()
                }
                removals.forEach {
                    if (data.remove(it) != null) changedKeys.add(it)
                }
                pending.forEach { (k, v) ->
                    data[k] = v
                    changedKeys.add(k)
                }
                changedKeys.forEach { key ->
                    listeners.forEach { it.onSharedPreferenceChanged(this@InMemorySharedPreferences, key) }
                }
            }
        }
    }
}
