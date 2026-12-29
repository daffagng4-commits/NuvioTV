package com.nuvio.tv.ui.screens.player.subtranslate

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local-only settings for Hybrid Subtitle Auto-Translate.
 * Stored in its own SharedPreferences file, completely separate from [LocalBackupSerializer],
 * so the Gemini API key is NEVER exported to backup JSON or exposed to Compose UI state.
 */
internal object SubtitleTranslateSettings {
    private const val PREFS_NAME = "subtitle_translate_settings"
    private const val KEY_AUTO_TRANSLATE = "auto_translate_enabled"
    private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    private const val MIN_API_KEY_LEN = 16
    private const val MAX_API_KEY_LEN = 256

    private val lock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedApiKey: String? = null

    private val _autoTranslateEnabled = MutableStateFlow(true)
    val autoTranslateEnabled: StateFlow<Boolean> = _autoTranslateEnabled.asStateFlow()

    private val _hasGeminiApiKey = MutableStateFlow(false)
    val hasGeminiApiKey: StateFlow<Boolean> = _hasGeminiApiKey.asStateFlow()

    private val _mlKitModelStatus = MutableStateFlow<MlKitModelState>(MlKitModelState.NotDownloaded)
    val mlKitModelStatus: StateFlow<MlKitModelState> = _mlKitModelStatus.asStateFlow()

    fun activeEngineModeLabel(hasKey: Boolean = _hasGeminiApiKey.value): String =
        if (hasKey) "Hybrid (Gemini + ML Kit)" else "Offline (ML Kit)"

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _autoTranslateEnabled.value = prefs.getBoolean(KEY_AUTO_TRANSLATE, true)
            val storedKey = prefs.getString(KEY_GEMINI_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
            cachedApiKey = storedKey
            _hasGeminiApiKey.value = storedKey != null
            initialized = true
        }
    }

    /** Internal accessor for HTTP client header injection only. Never log or pass to UI state. */
    fun getGeminiApiKey(): String? = cachedApiKey?.takeIf { it.isNotBlank() }

    fun setAutoTranslateEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        if (_autoTranslateEnabled.value == enabled) return
        _autoTranslateEnabled.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_TRANSLATE, enabled)
            .apply()
    }

    fun setGeminiApiKey(context: Context, rawKey: String?) {
        ensureLoaded(context)
        val cleaned = rawKey?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            cachedApiKey = cleaned
            _hasGeminiApiKey.value = cleaned != null
        }
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        if (cleaned == null) {
            editor.remove(KEY_GEMINI_API_KEY)
        } else {
            editor.putString(KEY_GEMINI_API_KEY, cleaned)
        }
        editor.apply()
    }

    fun clearGeminiApiKey(context: Context) {
        setGeminiApiKey(context, null)
    }

    fun updateMlKitModelState(state: MlKitModelState) {
        _mlKitModelStatus.value = state
    }

    fun validateApiKeyFormat(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length !in MIN_API_KEY_LEN..MAX_API_KEY_LEN) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        return trimmed
    }
}
