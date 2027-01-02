package com.nuvio.tv.core.server

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionHubAuthStoreTest {

    @Test
    fun pinPairingIssuesValid256BitTokenAndRevokeInvalidatesIt() {
        val prefs = InMemoryPrefs()
        val store = CompanionHubAuthStore(prefs)
        val pin = store.currentPin.value
        assertEquals(4, pin.length)

        val ok = store.pairWithPin(pin)
        assertTrue(ok is PinPairResult.Success)
        val token = (ok as PinPairResult.Success).deviceToken
        assertEquals(64, token.length) // 256-bit hex
        assertTrue(store.isValidDeviceToken(token))
        assertEquals(1, store.pairedDeviceCount.value)
        assertFalse(store.isValidDeviceToken("wrong-token"))

        store.revokeAllDevices()
        assertFalse(store.isValidDeviceToken(token))
        assertEquals(0, store.pairedDeviceCount.value)
    }

    @Test
    fun rateLimitsPinAfterFiveFailuresAndRecoversAfter60Seconds() {
        var now = 1_000_000L
        val store = CompanionHubAuthStore(InMemoryPrefs(), clockMs = { now })
        val wrongPin = if (store.currentPin.value == "0000") "9999" else "0000"

        repeat(CompanionHubAuthStore.MAX_PIN_FAILURES) {
            val res = store.pairWithPin(wrongPin)
            assertTrue(res is PinPairResult.InvalidPin)
        }
        val locked = store.pairWithPin(store.currentPin.value)
        assertTrue(locked is PinPairResult.RateLimited)
        assertTrue((locked as PinPairResult.RateLimited).retryAfterSeconds > 0)

        // Advance past 60s window -> unlocks
        now += CompanionHubAuthStore.PIN_RATE_WINDOW_MS + 1_000L
        val unlocked = store.pairWithPin(store.currentPin.value)
        assertTrue(unlocked is PinPairResult.Success)
    }

    @Test
    fun qrCodePairingAndRegeneratePinWorkCleanly() {
        val store = CompanionHubAuthStore(InMemoryPrefs())
        val code = store.currentQrPairCode.value
        assertNull(store.pairWithQrCode("invalid-code"))
        val token = store.pairWithQrCode(code)
        assertNotNull(token)
        assertTrue(store.isValidDeviceToken(token))

        val oldCode = store.currentQrPairCode.value
        store.regeneratePin()
        assertNotEquals(oldCode, store.currentQrPairCode.value)
        assertNull(store.pairWithQrCode(oldCode))
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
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
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { key?.let { pending[it] = value } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { key?.let { pending[it] = values?.toSet() } }
            override fun putInt(key: String?, value: Int) = apply { key?.let { pending[it] = value } }
            override fun putLong(key: String?, value: Long) = apply { key?.let { pending[it] = value } }
            override fun putFloat(key: String?, value: Float) = apply { key?.let { pending[it] = value } }
            override fun putBoolean(key: String?, value: Boolean) = apply { key?.let { pending[it] = value } }
            override fun remove(key: String?) = apply { key?.let { removals.add(it) } }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) -> data[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
