package com.nuvio.tv.core.server

/**
 * Thread-safe bridge connecting Companion Hub Tab 1 (Search) to SearchScreen.
 *
 * Strictly enforces Option 2B: typing works ONLY when SearchScreen is actively
 * mounted and resumed on the TV. When the TV is on any other screen, dispatches
 * return `searchActive = false` and NEVER trigger navigation.
 */
object CompanionHubSearchBridge {
    interface Listener {
        fun currentQuery(): String
        fun onLiveQuery(query: String)
        fun onSubmit(query: String)
    }

    data class DispatchResult(
        val ok: Boolean,
        val searchActive: Boolean,
        val message: String,
    )

    private val lock = Any()

    @Volatile
    private var activeListener: Listener? = null

    @Volatile
    private var lastSeq: Long = -1L

    fun register(listener: Listener) {
        synchronized(lock) {
            activeListener = listener
            lastSeq = -1L
        }
    }

    fun unregister(listener: Listener) {
        synchronized(lock) {
            if (activeListener === listener) {
                activeListener = null
                lastSeq = -1L
            }
        }
    }

    fun isSearchActive(): Boolean = activeListener != null

    fun currentQuery(): String = activeListener?.currentQuery().orEmpty()

    fun dispatchLiveQuery(rawQuery: String?, seq: Long): DispatchResult {
        val listener = activeListener ?: return DispatchResult(
            ok = false,
            searchActive = false,
            message = "Open Search on TV to type.",
        )
        val sanitized = sanitizePhoneSearchLiveQuery(rawQuery)
            ?: return DispatchResult(
                ok = false,
                searchActive = true,
                message = "Query too long (max ${PhoneSearchConfigServer.MAX_QUERY_LENGTH} chars).",
            )
        val shouldApply = synchronized(lock) {
            if (seq == 0L || seq > lastSeq) {
                lastSeq = seq
                true
            } else {
                false
            }
        }
        if (shouldApply) {
            listener.onLiveQuery(sanitized)
        }
        return DispatchResult(
            ok = true,
            searchActive = true,
            message = "Synced to TV Search.",
        )
    }

    fun dispatchSubmit(rawQuery: String?): DispatchResult {
        val listener = activeListener ?: return DispatchResult(
            ok = false,
            searchActive = false,
            message = "Open Search on TV to type.",
        )
        val sanitized = sanitizePhoneSearchQuery(rawQuery)
            ?: return DispatchResult(
                ok = false,
                searchActive = true,
                message = "Query is empty or too long.",
            )
        synchronized(lock) {
            lastSeq = -1L
        }
        listener.onSubmit(sanitized)
        return DispatchResult(
            ok = true,
            searchActive = true,
            message = "Search submitted on TV.",
        )
    }

    internal fun resetForTest() {
        synchronized(lock) {
            activeListener = null
            lastSeq = -1L
        }
    }
}
