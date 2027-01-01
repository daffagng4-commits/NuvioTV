package com.nuvio.tv.ui.screens.player.audiosync

internal fun newGuardedAudioSyncThread(name: String, body: () -> Unit): Thread =
    Thread(
        {
            try {
                body()
            } catch (t: Throwable) {
                SyncLog.w("audio sync thread '$name' failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        },
        name,
    ).apply {
        isDaemon = true
        uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { t, err ->
            SyncLog.w("uncaught exception on audio sync thread '${t.name}': ${err.javaClass.simpleName}: ${err.message}")
        }
    }

internal fun startAudioSyncThread(name: String, body: () -> Unit): Thread =
    newGuardedAudioSyncThread(name, body).apply { start() }
