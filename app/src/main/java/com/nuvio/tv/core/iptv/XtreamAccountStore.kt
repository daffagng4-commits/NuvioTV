package com.nuvio.tv.core.iptv

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Private local credential store for IPTV Lite (Xtream Codes).
 * Credentials live ONLY here — never inside Favorites, LocalBackupSerializer, or logs.
 */
@Singleton
class XtreamAccountStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _credentialsFlow = MutableStateFlow(readCredentialsFromPrefs(prefs))
    val credentialsFlow: StateFlow<XtreamCredentials?> = _credentialsFlow.asStateFlow()

    private val _isConfigured = MutableStateFlow(_credentialsFlow.value != null)
    val isConfigured: StateFlow<Boolean> = _isConfigured.asStateFlow()

    private val _accountInfoFlow = MutableStateFlow(readAccountInfoFromPrefs(prefs))
    val accountInfoFlow: StateFlow<XtreamAccountInfo?> = _accountInfoFlow.asStateFlow()

    fun currentCredentials(): XtreamCredentials? = _credentialsFlow.value

    fun save(credentials: XtreamCredentials, accountInfo: XtreamAccountInfo? = null) {
        val normalizedUrl = XtreamUrlBuilder.normalizeBaseUrl(credentials.serverUrl) ?: return
        val clean = credentials.copy(
            serverUrl = normalizedUrl,
            username = credentials.username.trim(),
            password = credentials.password,
        )
        prefs.edit().apply {
            putString(KEY_SERVER_URL, clean.serverUrl)
            putString(KEY_USERNAME, clean.username)
            putString(KEY_PASSWORD, clean.password)
            putString(KEY_PREFERRED_FORMAT, clean.preferredFormat.extension)
            if (accountInfo != null) {
                putString(KEY_ACCOUNT_STATUS, accountInfo.status)
                putString(KEY_ACCOUNT_EXP_DATE, accountInfo.expDate)
                if (accountInfo.activeCons != null) {
                    putInt(KEY_ACCOUNT_ACTIVE_CONS, accountInfo.activeCons)
                } else {
                    remove(KEY_ACCOUNT_ACTIVE_CONS)
                }
                if (accountInfo.maxConnections != null) {
                    putInt(KEY_ACCOUNT_MAX_CONS, accountInfo.maxConnections)
                } else {
                    remove(KEY_ACCOUNT_MAX_CONS)
                }
            }
        }.apply()

        _credentialsFlow.value = clean
        _isConfigured.value = true
        if (accountInfo != null) {
            _accountInfoFlow.value = accountInfo
        }
    }

    fun updatePreferredFormat(format: XtreamStreamFormat) {
        val current = _credentialsFlow.value ?: return
        val updated = current.copy(preferredFormat = format)
        prefs.edit().putString(KEY_PREFERRED_FORMAT, format.extension).apply()
        _credentialsFlow.value = updated
    }

    fun clear() {
        prefs.edit().clear().apply()
        _credentialsFlow.value = null
        _accountInfoFlow.value = null
        _isConfigured.value = false
    }

    companion object {
        const val PREFS_NAME = "nuvio_xtream_account_private"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_PREFERRED_FORMAT = "preferred_format"
        private const val KEY_ACCOUNT_STATUS = "account_status"
        private const val KEY_ACCOUNT_EXP_DATE = "account_exp_date"
        private const val KEY_ACCOUNT_ACTIVE_CONS = "account_active_cons"
        private const val KEY_ACCOUNT_MAX_CONS = "account_max_cons"

        fun readCredentials(context: Context): XtreamCredentials? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return readCredentialsFromPrefs(prefs)
        }

        private fun readCredentialsFromPrefs(prefs: SharedPreferences): XtreamCredentials? {
            val serverUrl = prefs.getString(KEY_SERVER_URL, null)?.takeIf { it.isNotBlank() } ?: return null
            val username = prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() } ?: return null
            val password = prefs.getString(KEY_PASSWORD, null)?.takeIf { it.isNotBlank() } ?: return null
            val format = XtreamStreamFormat.fromNameOrExtension(
                prefs.getString(KEY_PREFERRED_FORMAT, XtreamStreamFormat.HLS_M3U8.extension),
            )
            return XtreamCredentials(
                serverUrl = serverUrl,
                username = username,
                password = password,
                preferredFormat = format,
            )
        }

        private fun readAccountInfoFromPrefs(prefs: SharedPreferences): XtreamAccountInfo? {
            val status = prefs.getString(KEY_ACCOUNT_STATUS, null)?.takeIf { it.isNotBlank() } ?: return null
            val expDate = prefs.getString(KEY_ACCOUNT_EXP_DATE, null)?.takeIf { it.isNotBlank() }
            val activeCons = if (prefs.contains(KEY_ACCOUNT_ACTIVE_CONS)) prefs.getInt(KEY_ACCOUNT_ACTIVE_CONS, 0) else null
            val maxCons = if (prefs.contains(KEY_ACCOUNT_MAX_CONS)) prefs.getInt(KEY_ACCOUNT_MAX_CONS, 0) else null
            return XtreamAccountInfo(
                status = status,
                expDate = expDate,
                activeCons = activeCons,
                maxConnections = maxCons,
            )
        }
    }
}
