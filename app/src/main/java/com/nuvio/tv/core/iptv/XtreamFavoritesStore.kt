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
 * Lightweight pinned favorites store for IPTV Lite.
 * Strictly stores ONLY credential-free channel metadata (streamId, name, categoryId, streamIcon).
 */
@Singleton
class XtreamFavoritesStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<List<XtreamFavoriteChannel>>() {}.type

    private val _favorites = MutableStateFlow(loadFavorites())
    val favorites: StateFlow<List<XtreamFavoriteChannel>> = _favorites.asStateFlow()

    fun isFavorite(streamId: Int): Boolean = _favorites.value.any { it.streamId == streamId }

    fun toggleFavorite(channel: XtreamLiveChannel): Boolean {
        val current = _favorites.value
        val exists = current.any { it.streamId == channel.streamId }
        val updated = if (exists) {
            current.filterNot { it.streamId == channel.streamId }
        } else {
            listOf(
                XtreamFavoriteChannel(
                    streamId = channel.streamId,
                    name = channel.name,
                    categoryId = channel.categoryId,
                    streamIcon = channel.streamIcon,
                ),
            ) + current
        }
        persist(updated)
        _favorites.value = updated
        return !exists
    }

    fun replaceAll(items: List<XtreamFavoriteChannel>) {
        val cleaned = items
            .filter { it.streamId > 0 && it.name.isNotBlank() && it.categoryId.isNotBlank() }
            .distinctBy { it.streamId }
        persist(cleaned)
        _favorites.value = cleaned
    }

    fun clear() {
        prefs.edit().remove(KEY_FAVORITES_JSON).apply()
        _favorites.value = emptyList()
    }

    private fun loadFavorites(): List<XtreamFavoriteChannel> {
        val json = prefs.getString(KEY_FAVORITES_JSON, null) ?: return emptyList()
        return runCatching {
            gson.fromJson<List<XtreamFavoriteChannel>>(json, listType).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun persist(items: List<XtreamFavoriteChannel>) {
        prefs.edit().putString(KEY_FAVORITES_JSON, gson.toJson(items)).apply()
    }

    companion object {
        private const val PREFS_NAME = "nuvio_xtream_favorites"
        private const val KEY_FAVORITES_JSON = "favorites_json"
    }
}
