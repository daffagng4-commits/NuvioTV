package com.nuvio.tv.core.server

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class PinPairResult {
    data class Success(val deviceToken: String) : PinPairResult()
    data class InvalidPin(val remainingAttempts: Int) : PinPairResult()
    data class RateLimited(val retryAfterSeconds: Int) : PinPairResult()
}

/**
 * Private LAN authentication & device pairing store for Nuvio Companion Hub.
 *
 * Security guarantees:
 * - Paired tokens are cryptographically random 256-bit hex strings.
 * - Constant-time comparisons (`MessageDigest.isEqual`) for tokens, PIN, and QR pair code.
 * - Brute-force PIN protection: max [MAX_PIN_FAILURES] failed attempts per [PIN_RATE_WINDOW_MS].
 * - NEVER logs PINs, QR pair codes, or paired device tokens.
 * - NEVER exported into LocalBackupSerializer JSON.
 */
@Singleton
class CompanionHubAuthStore internal constructor(
    private val prefs: SharedPreferences,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val random = SecureRandom()
    private val lock = Any()
    private val failedPinTimestamps = ArrayDeque<Long>()

    private val _hubEnabled = MutableStateFlow(prefs.getBoolean(KEY_HUB_ENABLED, true))
    val hubEnabled: StateFlow<Boolean> = _hubEnabled.asStateFlow()

    private var pairedTokens: Set<String> = prefs.getStringSet(KEY_PAIRED_TOKENS, emptySet()).orEmpty().toSet()

    private val _pairedDeviceCount = MutableStateFlow(pairedTokens.size)
    val pairedDeviceCount: StateFlow<Int> = _pairedDeviceCount.asStateFlow()

    private val _currentPin = MutableStateFlow(generateFourDigitPin())
    val currentPin: StateFlow<String> = _currentPin.asStateFlow()

    private val _currentQrPairCode = MutableStateFlow(generateRandomHex(16))
    val currentQrPairCode: StateFlow<String> = _currentQrPairCode.asStateFlow()

    fun setHubEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HUB_ENABLED, enabled).apply()
        _hubEnabled.value = enabled
    }

    fun isValidDeviceToken(candidate: String?): Boolean {
        val clean = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val candidateBytes = clean.toByteArray(StandardCharsets.UTF_8)
        synchronized(lock) {
            return pairedTokens.any { stored ->
                MessageDigest.isEqual(stored.toByteArray(StandardCharsets.UTF_8), candidateBytes)
            }
        }
    }

    fun pairWithPin(rawPin: String?): PinPairResult {
        val now = clockMs()
        val pin = rawPin?.trim().orEmpty()
        synchronized(lock) {
            pruneOldFailures(now)
            if (failedPinTimestamps.size >= MAX_PIN_FAILURES) {
                val oldest = failedPinTimestamps.first()
                val remainingMs = (PIN_RATE_WINDOW_MS - (now - oldest)).coerceAtLeast(1_000L)
                val retrySec = ((remainingMs + 999L) / 1_000L).toInt()
                return PinPairResult.RateLimited(retryAfterSeconds = retrySec)
            }
            val expectedBytes = _currentPin.value.toByteArray(StandardCharsets.UTF_8)
            val providedBytes = pin.toByteArray(StandardCharsets.UTF_8)
            val matches = pin.length == 4 && MessageDigest.isEqual(expectedBytes, providedBytes)
            if (!matches) {
                failedPinTimestamps.addLast(now)
                val remaining = (MAX_PIN_FAILURES - failedPinTimestamps.size).coerceAtLeast(0)
                return PinPairResult.InvalidPin(remainingAttempts = remaining)
            }
            failedPinTimestamps.clear()
            return PinPairResult.Success(issueAndPersistDeviceToken())
        }
    }

    fun pairWithQrCode(rawCode: String?): String? {
        val code = rawCode?.trim().orEmpty()
        if (code.isEmpty()) return null
        synchronized(lock) {
            val expectedBytes = _currentQrPairCode.value.toByteArray(StandardCharsets.UTF_8)
            val providedBytes = code.toByteArray(StandardCharsets.UTF_8)
            if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
                return null
            }
            return issueAndPersistDeviceToken()
        }
    }

    fun regeneratePin(): String {
        synchronized(lock) {
            val newPin = generateFourDigitPin()
            val newCode = generateRandomHex(16)
            failedPinTimestamps.clear()
            _currentPin.value = newPin
            _currentQrPairCode.value = newCode
            return newPin
        }
    }

    fun revokeAllDevices() {
        synchronized(lock) {
            pairedTokens = emptySet()
            prefs.edit().remove(KEY_PAIRED_TOKENS).apply()
            _pairedDeviceCount.value = 0
            _currentQrPairCode.value = generateRandomHex(16)
            _currentPin.value = generateFourDigitPin()
            failedPinTimestamps.clear()
        }
    }

    private fun issueAndPersistDeviceToken(): String {
        val token = generateRandomHex(32) // 256-bit random token
        val updated = pairedTokens + token
        pairedTokens = updated
        prefs.edit().putStringSet(KEY_PAIRED_TOKENS, updated.toSet()).apply()
        _pairedDeviceCount.value = updated.size
        return token
    }

    private fun pruneOldFailures(nowMs: Long) {
        val cutoff = nowMs - PIN_RATE_WINDOW_MS
        while (failedPinTimestamps.isNotEmpty() && failedPinTimestamps.first() <= cutoff) {
            failedPinTimestamps.removeFirst()
        }
    }

    private fun generateFourDigitPin(): String {
        val value = random.nextInt(10_000)
        return "%04d".format(value)
    }

    private fun generateRandomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val PREFS_NAME = "nuvio_companion_hub_auth_private"
        const val MAX_PIN_FAILURES = 5
        const val PIN_RATE_WINDOW_MS = 60_000L
        private const val KEY_HUB_ENABLED = "hub_enabled"
        private const val KEY_PAIRED_TOKENS = "paired_tokens"
    }
}
