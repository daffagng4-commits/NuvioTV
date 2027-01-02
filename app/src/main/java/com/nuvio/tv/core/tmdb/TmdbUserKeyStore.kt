package com.nuvio.tv.core.tmdb

import android.content.Context
import com.nuvio.tv.BuildConfig
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local-only store for an optional user-supplied TMDB API key.
 * Stored in its own SharedPreferences file, completely separate from backup exports,
 * so the key is NEVER exported to JSON, logged, or exposed raw to Compose UI state.
 */
object TmdbUserKeyStore {
    private const val PREFS_NAME = "tmdb_user_key_store"
    private const val KEY_TMDB_API_KEY = "tmdb_api_key"
    private const val MIN_API_KEY_LEN = 16
    private const val MAX_API_KEY_LEN = 128

    private val lock = Any()
    private val version = AtomicLong(0L)

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedUserKey: String? = null

    private val _hasUserKey = MutableStateFlow(false)
    val hasUserKey: StateFlow<Boolean> = _hasUserKey.asStateFlow()

    fun keyVersion(): Long = version.get()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val stored = prefs.getString(KEY_TMDB_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
            cachedUserKey = stored
            _hasUserKey.value = stored != null
            if (stored != null) {
                version.incrementAndGet()
            }
            initialized = true
        }
    }

    /** Returns the user's saved TMDB API key when present, otherwise falls back to BuildConfig.TMDB_API_KEY. */
    fun effectiveApiKey(): String =
        cachedUserKey?.takeIf { it.isNotBlank() } ?: BuildConfig.TMDB_API_KEY

    fun setUserApiKey(context: Context, rawKey: String?) {
        ensureLoaded(context)
        val cleaned = rawKey?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            cachedUserKey = cleaned
            _hasUserKey.value = cleaned != null
            version.incrementAndGet()
        }
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        if (cleaned == null) {
            editor.remove(KEY_TMDB_API_KEY)
        } else {
            editor.putString(KEY_TMDB_API_KEY, cleaned)
        }
        editor.apply()
    }

    fun clearUserApiKey(context: Context) {
        setUserApiKey(context, null)
    }

    fun validateApiKeyFormat(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length !in MIN_API_KEY_LEN..MAX_API_KEY_LEN) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        return trimmed
    }

    private val API_KEY_QUERY_REGEX = Regex(
        pattern = "([?&]api_key=)([^&\\s\"'\\)\\]]+)",
        option = RegexOption.IGNORE_CASE,
    )

    fun redactForLog(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        var redacted = API_KEY_QUERY_REGEX.replace(input) { match ->
            "${match.groupValues[1]}<redacted>"
        }
        val activeKey = cachedUserKey?.takeIf { it.isNotBlank() }
        if (activeKey != null) {
            redacted = redacted.replace(activeKey, "<redacted>")
        }
        return redacted
    }

    internal fun setUserKeyForTest(key: String?) {
        val cleaned = key?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            cachedUserKey = cleaned
            _hasUserKey.value = cleaned != null
            version.incrementAndGet()
        }
    }
}
