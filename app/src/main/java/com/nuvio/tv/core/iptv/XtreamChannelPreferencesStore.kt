package com.nuvio.tv.core.iptv

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Credential-free local preferences for IPTV Lite+:
 * - Hidden category IDs (to declutter noisy provider category lists)
 * - Recent channels (max [MAX_RECENT_CHANNELS] unique, newest-first)
 *
 * Strictly NEVER stores server URLs, usernames, passwords, or playable URLs.
 * Only hidden category IDs (credential-free) may be included in LocalBackupSerializer JSON.
 */
@Singleton
class XtreamChannelPreferencesStore internal constructor(
    private val prefs: SharedPreferences,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val gson = Gson()
    private val listType = object : TypeToken<List<XtreamFavoriteChannel>>() {}.type

    private val _hiddenCategoryIds = MutableStateFlow(loadHiddenCategoryIds(prefs))
    val hiddenCategoryIds: StateFlow<Set<String>> = _hiddenCategoryIds.asStateFlow()

    private val _recentChannels = MutableStateFlow(loadRecentChannels(prefs, gson, listType))
    val recentChannels: StateFlow<List<XtreamFavoriteChannel>> = _recentChannels.asStateFlow()

    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
        when (key) {
            KEY_HIDDEN_CATEGORY_IDS -> _hiddenCategoryIds.value = loadHiddenCategoryIds(sharedPrefs)
            KEY_RECENT_CHANNELS_JSON -> _recentChannels.value = loadRecentChannels(sharedPrefs, gson, listType)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(changeListener)
    }

    fun isCategoryHidden(categoryId: String): Boolean =
        categoryId in _hiddenCategoryIds.value

    fun toggleHideCategory(categoryId: String): Boolean {
        val current = _hiddenCategoryIds.value
        val nowHidden = categoryId !in current
        val updated = if (nowHidden) current + categoryId else current - categoryId
        prefs.edit().putStringSet(KEY_HIDDEN_CATEGORY_IDS, updated.toSet()).apply()
        _hiddenCategoryIds.value = updated
        return nowHidden
    }

    fun unhideCategory(categoryId: String) {
        val current = _hiddenCategoryIds.value
        if (categoryId !in current) return
        val updated = current - categoryId
        prefs.edit().putStringSet(KEY_HIDDEN_CATEGORY_IDS, updated.toSet()).apply()
        _hiddenCategoryIds.value = updated
    }

    fun setHiddenCategoryIds(ids: Set<String>) {
        val cleaned = ids.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        prefs.edit().putStringSet(KEY_HIDDEN_CATEGORY_IDS, cleaned).apply()
        _hiddenCategoryIds.value = cleaned
    }

    fun clearHiddenCategories() {
        prefs.edit().remove(KEY_HIDDEN_CATEGORY_IDS).apply()
        _hiddenCategoryIds.value = emptySet()
    }

    fun recordRecent(channel: XtreamLiveChannel) {
        val updated = writeRecentToPrefs(prefs, gson, listType, channel)
        _recentChannels.value = updated
    }

    fun clearRecent() {
        prefs.edit().remove(KEY_RECENT_CHANNELS_JSON).apply()
        _recentChannels.value = emptyList()
    }

    companion object {
        const val PREFS_NAME = "nuvio_xtream_channel_prefs"
        const val MAX_RECENT_CHANNELS = 15
        private const val KEY_HIDDEN_CATEGORY_IDS = "hidden_category_ids"
        private const val KEY_RECENT_CHANNELS_JSON = "recent_channels_json"

        fun recordRecent(context: Context, channel: XtreamLiveChannel) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val gson = Gson()
            val listType = object : TypeToken<List<XtreamFavoriteChannel>>() {}.type
            writeRecentToPrefs(prefs, gson, listType, channel)
        }

        private fun loadHiddenCategoryIds(prefs: SharedPreferences): Set<String> =
            prefs.getStringSet(KEY_HIDDEN_CATEGORY_IDS, emptySet()).orEmpty().toSet()

        private fun loadRecentChannels(
            prefs: SharedPreferences,
            gson: Gson,
            listType: java.lang.reflect.Type,
        ): List<XtreamFavoriteChannel> {
            val json = prefs.getString(KEY_RECENT_CHANNELS_JSON, null) ?: return emptyList()
            return runCatching {
                gson.fromJson<List<XtreamFavoriteChannel>>(json, listType).orEmpty()
            }.getOrDefault(emptyList())
        }

        private fun writeRecentToPrefs(
            prefs: SharedPreferences,
            gson: Gson,
            listType: java.lang.reflect.Type,
            channel: XtreamLiveChannel,
        ): List<XtreamFavoriteChannel> {
            val current = loadRecentChannels(prefs, gson, listType)
            val entry = XtreamFavoriteChannel(
                streamId = channel.streamId,
                name = channel.name,
                categoryId = channel.categoryId,
                streamIcon = channel.streamIcon,
            )
            val updated = (listOf(entry) + current.filterNot { it.streamId == channel.streamId })
                .take(MAX_RECENT_CHANNELS)
            prefs.edit().putString(KEY_RECENT_CHANNELS_JSON, gson.toJson(updated)).apply()
            return updated
        }
    }
}
