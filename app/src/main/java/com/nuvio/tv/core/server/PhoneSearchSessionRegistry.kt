package com.nuvio.tv.core.server

import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe singleton registry for the active [PhoneSearchConfigServer] session so playback
 * start and app backgrounding can cleanly stop the LAN server from a single entry point.
 */
object PhoneSearchSessionRegistry {
    private data class ActiveSession(
        val server: PhoneSearchConfigServer,
        val onStopped: (() -> Unit)? = null,
    )

    private val active = AtomicReference<ActiveSession?>(null)

    fun register(server: PhoneSearchConfigServer, onStopped: (() -> Unit)? = null) {
        val previous = active.getAndSet(ActiveSession(server, onStopped))
        if (previous != null && previous.server !== server) {
            runCatching { previous.server.stop() }
            runCatching { previous.onStopped?.invoke() }
        }
    }

    fun unregister(server: PhoneSearchConfigServer) {
        while (true) {
            val current = active.get() ?: return
            if (current.server !== server) return
            if (active.compareAndSet(current, null)) return
        }
    }

    fun stopActive() {
        val session = active.getAndSet(null) ?: return
        runCatching { session.server.stop() }
        runCatching { session.onStopped?.invoke() }
    }

    internal fun hasActiveSession(): Boolean = active.get() != null
}
