package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlin.math.abs

/**
 * Lightweight LRU store mapping episodic seriesContentId -> playback speed.
 * Movies and live channels never persist or restore non-1.0x speed.
 */
class SeriesPlaybackSpeedStore internal constructor(
    private val prefs: SharedPreferences,
) {
    private val gson = Gson()
    private val mapType = object : TypeToken<LinkedHashMap<String, Float>>() {}.type
    private val lock = Any()

    fun saveSpeed(seriesContentId: String?, speed: Float) {
        val key = normalizeSeriesId(seriesContentId) ?: return
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        synchronized(lock) {
            val entries = loadMapLocked()
            entries.remove(key)
            if (abs(clamped - 1f) >= EPSILON) {
                entries[key] = clamped
                while (entries.size > MAX_ENTRIES) {
                    val eldestKey = entries.entries.firstOrNull()?.key ?: break
                    entries.remove(eldestKey)
                }
            }
            persistLocked(entries)
        }
    }

    fun loadSpeed(seriesContentId: String?): Float? {
        val key = normalizeSeriesId(seriesContentId) ?: return null
        synchronized(lock) {
            val entries = loadMapLocked()
            val value = entries.remove(key) ?: return null
            if (!value.isFinite() || abs(value - 1f) < EPSILON) {
                persistLocked(entries)
                return null
            }
            val clamped = value.coerceIn(MIN_SPEED, MAX_SPEED)
            entries[key] = clamped
            persistLocked(entries)
            return clamped
        }
    }

    internal fun entryCount(): Int = synchronized(lock) { loadMapLocked().size }

    private fun loadMapLocked(): LinkedHashMap<String, Float> {
        val raw = prefs.getString(KEY_MAP_JSON, null) ?: return LinkedHashMap()
        return runCatching {
            gson.fromJson<LinkedHashMap<String, Float>>(raw, mapType) ?: LinkedHashMap()
        }.getOrDefault(LinkedHashMap())
    }

    private fun persistLocked(entries: LinkedHashMap<String, Float>) {
        prefs.edit().putString(KEY_MAP_JSON, gson.toJson(entries)).apply()
    }

    companion object {
        const val PREFS_NAME = "nuvio_series_playback_speed"
        const val MAX_ENTRIES = 100
        private const val KEY_MAP_JSON = "series_speed_map_json"
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 3.0f
        private const val EPSILON = 0.001f
        private val EPISODE_SUFFIX_REGEX = Regex(":\\d+:\\d+$")

        @Volatile
        private var instance: SeriesPlaybackSpeedStore? = null

        fun get(context: Context): SeriesPlaybackSpeedStore {
            return instance ?: synchronized(this) {
                instance ?: SeriesPlaybackSpeedStore(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                ).also { instance = it }
            }
        }

        fun isEpisodicPlayback(
            contentType: String?,
            season: Int?,
            episode: Int?,
        ): Boolean {
            if (LivePlaybackUiPolicy.isLiveContentType(contentType)) return false
            if (contentType.equals("movie", ignoreCase = true)) return false
            return season != null ||
                episode != null ||
                contentType.equals("series", ignoreCase = true) ||
                contentType.equals("anime", ignoreCase = true)
        }

        fun normalizeSeriesId(contentId: String?): String? {
            val trimmed = contentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return trimmed.replace(EPISODE_SUFFIX_REGEX, "").takeIf { it.isNotEmpty() }
        }
    }
}
