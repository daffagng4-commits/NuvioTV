package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import android.content.pm.ApplicationInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android initialization entry point for on-device Silero VAD audio subtitle sync.
 * Thread and ISO-3 language helpers ([startAudioSyncThread], [audioSyncIso3Language]) live in
 * `AudioSyncCompat.kt` in this same package.
 */
internal object AudioSyncPlatform {
    private const val PREFERENCES_NAME = "audio_sync_settings"
    private val initialized = AtomicBoolean(false)

    /** Installs [AudioSyncSettings] persistence and primes [SileroVadBundle]. Safe to repeat. */
    fun ensureInitialized(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        SyncLog.debugEnabled =
            (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        AudioSyncSettings.installPersistence(
            load = { key ->
                if (preferences.contains(key)) preferences.getBoolean(key, false) else null
            },
            save = { key, value ->
                preferences.edit().putBoolean(key, value).apply()
            },
            loadString = { key ->
                preferences.getString(key, null)
            },
            saveString = { key, value ->
                preferences.edit().putString(key, value).apply()
            },
        )
        SileroVadBundle.initialize(appContext)
    }
}
