package com.nuvio.tv.ui.screens.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

@UnstableApi
internal object SmoothSpeedProbe {
    private const val CACHE_TTL_MS = 20 * 60_000L
    private const val MAX_PROBE_BYTES = 6L * 1024L * 1024L
    private const val PROBE_TIMEOUT_MS = 3_200L
    private const val FALLBACK_PROBE_URL = "https://speed.cloudflare.com/__down?bytes=6291456"

    private data class CachedSpeed(
        val networkSignature: String,
        val speedMbps: Double,
        val measuredAtMs: Long,
    )

    @Volatile
    private var cached: CachedSpeed? = null

    suspend fun measureOrCached(
        context: Context,
        candidateUrl: String? = null,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Double? = withContext(Dispatchers.IO) {
        val signature = networkSignature(context)
        val existing = cached
        if (!forceRefresh &&
            existing != null &&
            existing.networkSignature == signature &&
            nowMs - existing.measuredAtMs < CACHE_TTL_MS
        ) {
            return@withContext existing.speedMbps
        }

        val probeUrl = candidateUrl?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: FALLBACK_PROBE_URL

        val measured = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            runDownloadProbe(probeUrl)
        } ?: if (probeUrl != FALLBACK_PROBE_URL) {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) { runDownloadProbe(FALLBACK_PROBE_URL) }
        } else {
            null
        }

        if (measured != null && measured > 0.0) {
            cached = CachedSpeed(
                networkSignature = signature,
                speedMbps = measured,
                measuredAtMs = nowMs,
            )
            return@withContext measured
        }
        existing?.takeIf { it.networkSignature == signature }?.speedMbps
    }

    private fun runDownloadProbe(url: String): Double? {
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-${MAX_PROBE_BYTES - 1}")
                .build()
            PlayerPlaybackNetworking.playbackHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val stream = response.body.byteStream()
                val buffer = ByteArray(32 * 1024)
                var totalBytes = 0L
                val startedAtNs = System.nanoTime()
                val deadlineNs = startedAtNs + 2_800_000_000L
                while (totalBytes < MAX_PROBE_BYTES && System.nanoTime() < deadlineNs) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                }
                val elapsedMs = ((System.nanoTime() - startedAtNs) / 1_000_000.0).coerceAtLeast(1.0)
                if (totalBytes < 64L * 1024L) return@use null
                (totalBytes * 8.0) / (elapsedMs * 1000.0)
            }
        }.getOrNull()
    }

    private fun networkSignature(context: Context): String {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching "unknown"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = cm.activeNetwork ?: return@runCatching "none"
                val caps = cm.getNetworkCapabilities(active) ?: return@runCatching "none"
                val transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                    else -> "other"
                }
                "$transport:${active.hashCode()}"
            } else {
                "legacy"
            }
        }.getOrDefault("unknown")
    }
}
