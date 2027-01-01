package com.nuvio.tv.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SpeedTestSource {
    FAST_COM,
    CLOUDFLARE_FALLBACK,
    DIRECT_STREAM_FALLBACK,
}

data class CachedSpeedResult(
    val networkSignature: String,
    val downloadMbps: Double,
    val latencyMs: Long?,
    val source: SpeedTestSource,
    val measuredAtMs: Long,
)

/**
 * Shared thread-safe speed test cache (20-minute TTL per active network signature)
 * used by both Network Settings Speed Test and StreamScreen "Lancar" ranking.
 */
object SpeedTestCache {
    const val CACHE_TTL_MS = 20 * 60_000L

    @Volatile
    private var entry: CachedSpeedResult? = null

    fun getFresh(
        networkSignature: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CachedSpeedResult? {
        val current = entry ?: return null
        if (current.networkSignature != networkSignature) return null
        if (nowMs - current.measuredAtMs >= CACHE_TTL_MS) return null
        if (current.downloadMbps <= 0.0) return null
        return current
    }

    fun put(
        networkSignature: String,
        downloadMbps: Double,
        latencyMs: Long? = null,
        source: SpeedTestSource,
        nowMs: Long = System.currentTimeMillis(),
    ): CachedSpeedResult {
        val updated = CachedSpeedResult(
            networkSignature = networkSignature,
            downloadMbps = downloadMbps,
            latencyMs = latencyMs ?: entry?.takeIf { it.networkSignature == networkSignature }?.latencyMs,
            source = source,
            measuredAtMs = nowMs,
        )
        entry = updated
        return updated
    }

    fun clear() {
        entry = null
    }
}

/**
 * Shared multi-connection fast.com speed test engine with TCP slow-start warm-up
 * and Cloudflare fallback.
 */
object FastComSpeedTester {
    private const val FAST_COM_URL = "https://fast.com"
    private const val CLOUDFLARE_TRACE_URL = "https://cloudflare.com/cdn-cgi/trace"
    private const val CLOUDFLARE_FALLBACK_URL = "https://speed.cloudflare.com/__down?bytes=10485760"
    private const val USER_AGENT = "Mozilla/5.0"

    private val SCRIPT_PATH_REGEX = Regex("""<script src="(/app[^"]+\.js)"""")
    private val TOKEN_REGEX = Regex("""token:"([^"]+)"""")

    fun extractScriptPath(html: String): String? =
        SCRIPT_PATH_REGEX.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    fun extractApiToken(js: String): String? =
        TOKEN_REGEX.find(js)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    fun extractTargetUrls(apiJson: String): List<String> {
        return runCatching {
            val root = JsonParser.parseString(apiJson).asJsonObject
            val targets = root.getAsJsonArray("targets") ?: return emptyList()
            buildList {
                for (element in targets) {
                    if (!element.isJsonObject) continue
                    val url = element.asJsonObject.get("url")?.asString?.trim()
                    if (!url.isNullOrEmpty()) add(url)
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun measureDownloadWithFallback(
        networkSignature: String,
        forceRefresh: Boolean,
        latencyMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        fastComRunner: suspend () -> Double,
        fallbackRunner: suspend () -> Pair<Double, SpeedTestSource>,
    ): CachedSpeedResult? {
        if (!forceRefresh) {
            SpeedTestCache.getFresh(networkSignature, nowMs)?.let { return it }
        }
        val fastMbps = runCatching { fastComRunner() }.getOrDefault(0.0)
        if (fastMbps > 0.0) {
            return SpeedTestCache.put(
                networkSignature = networkSignature,
                downloadMbps = fastMbps,
                latencyMs = latencyMs,
                source = SpeedTestSource.FAST_COM,
                nowMs = nowMs,
            )
        }
        val fallback = runCatching { fallbackRunner() }.getOrNull()
        if (fallback != null && fallback.first > 0.0) {
            return SpeedTestCache.put(
                networkSignature = networkSignature,
                downloadMbps = fallback.first,
                latencyMs = latencyMs,
                source = fallback.second,
                nowMs = nowMs,
            )
        }
        return SpeedTestCache.getFresh(networkSignature, nowMs)
    }

    suspend fun measureLatencyMs(): Long = withContext(Dispatchers.IO) {
        var totalMs = 0L
        repeat(3) {
            val conn = (URL(CLOUDFLARE_TRACE_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            try {
                val t0 = System.currentTimeMillis()
                conn.connect()
                conn.inputStream.use { it.read() }
                totalMs += (System.currentTimeMillis() - t0).coerceAtLeast(0L)
            } finally {
                conn.disconnect()
            }
        }
        totalMs / 3L
    }

    suspend fun fetchFastComUrls(
        httpGet: suspend (String) -> String = ::httpGetText,
    ): List<String> {
        val html = httpGet(FAST_COM_URL)
        val scriptPath = extractScriptPath(html)
            ?: throw IllegalStateException("fast.com script path missing")
        val js = httpGet("$FAST_COM_URL$scriptPath")
        val token = extractApiToken(js)
            ?: throw IllegalStateException("fast.com API token missing")
        val apiUrl = "https://api.fast.com/netflix/speedtest/v2?https=true&token=$token&urlCount=15"
        val apiJson = httpGet(apiUrl)
        val urls = extractTargetUrls(apiJson)
        if (urls.isEmpty()) throw IllegalStateException("fast.com returned no target URLs")
        return urls
    }

    suspend fun runFastComParallelDownload(
        urls: List<String>,
        durationMs: Long,
        connectionsPerUrl: Int,
        maxTotalStreams: Int,
        warmupMs: Long = 400L,
    ): Double = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext 0.0
        val streams = urls.flatMap { url -> List(connectionsPerUrl) { url } }.take(maxTotalStreams)
        val effectiveWarmupMs = warmupMs.coerceIn(0L, (durationMs / 3L).coerceAtLeast(0L))
        val totalBytes = AtomicLong(0L)
        val measuredBytes = AtomicLong(0L)
        val warmupDone = AtomicBoolean(effectiveWarmupMs == 0L)
        val startTimeMs = System.currentTimeMillis()
        val deadlineMs = startTimeMs + durationMs
        val measureStartMs = AtomicLong(if (effectiveWarmupMs == 0L) startTimeMs else 0L)

        coroutineScope {
            val warmupJob = if (effectiveWarmupMs > 0L) {
                launch {
                    delay(effectiveWarmupMs)
                    measureStartMs.set(System.currentTimeMillis())
                    warmupDone.set(true)
                }
            } else {
                null
            }

            val jobs = streams.map { url ->
                async {
                    val buf = ByteArray(65536)
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL(url).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 5_000
                            readTimeout = 15_000
                            setRequestProperty("User-Agent", USER_AGENT)
                            connect()
                        }
                        conn.inputStream.use { stream ->
                            var read = 0
                            while (System.currentTimeMillis() < deadlineMs &&
                                stream.read(buf).also { read = it } != -1
                            ) {
                                totalBytes.addAndGet(read.toLong())
                                if (warmupDone.get()) {
                                    measuredBytes.addAndGet(read.toLong())
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        conn?.disconnect()
                    }
                }
            }
            jobs.awaitAll()
            warmupJob?.cancel()
        }

        val endMs = System.currentTimeMillis()
        val mStart = measureStartMs.get()
        val mBytes = measuredBytes.get()
        return@withContext if (mStart > 0L && mBytes > 0L) {
            val elapsedMs = (endMs - mStart).coerceAtLeast(1L)
            (mBytes * 8.0) / (elapsedMs * 1000.0)
        } else {
            val totalElapsedMs = (endMs - startTimeMs).coerceAtLeast(1L)
            (totalBytes.get() * 8.0) / (totalElapsedMs * 1000.0)
        }
    }

    /** Full 10s multi-connection fast.com test used by Network Settings (updates shared cache). */
    suspend fun measureFullDownloadMbps(
        context: Context,
        latencyMs: Long? = null,
        forceRefresh: Boolean = true,
    ): Double {
        val signature = networkSignature(context)
        val urls = fetchFastComUrls()
        val mbps = runFastComParallelDownload(
            urls = urls,
            durationMs = 10_000L,
            connectionsPerUrl = 4,
            maxTotalStreams = 60,
            warmupMs = 500L,
        )
        if (mbps > 0.0 && forceRefresh) {
            SpeedTestCache.put(
                networkSignature = signature,
                downloadMbps = mbps,
                latencyMs = latencyMs,
                source = SpeedTestSource.FAST_COM,
            )
        }
        return mbps
    }

    /** Quick (~3.5s) multi-connection fast.com probe sharing the 20-minute cache with Settings. */
    suspend fun measureQuickOrCachedMbps(
        context: Context,
        fallbackUrl: String? = null,
        forceRefresh: Boolean = false,
    ): Double? {
        val signature = networkSignature(context)
        val result = measureDownloadWithFallback(
            networkSignature = signature,
            forceRefresh = forceRefresh,
            fastComRunner = {
                val urls = fetchFastComUrls()
                runFastComParallelDownload(
                    urls = urls,
                    durationMs = 3_500L,
                    connectionsPerUrl = 2,
                    maxTotalStreams = 24,
                    warmupMs = 400L,
                )
            },
            fallbackRunner = {
                val cfMbps = runFastComParallelDownload(
                    urls = listOf(CLOUDFLARE_FALLBACK_URL),
                    durationMs = 3_200L,
                    connectionsPerUrl = 4,
                    maxTotalStreams = 4,
                    warmupMs = 300L,
                )
                if (cfMbps > 0.0) {
                    cfMbps to SpeedTestSource.CLOUDFLARE_FALLBACK
                } else if (!fallbackUrl.isNullOrBlank() &&
                    (fallbackUrl.startsWith("http://", ignoreCase = true) ||
                        fallbackUrl.startsWith("https://", ignoreCase = true))
                ) {
                    val directMbps = runFastComParallelDownload(
                        urls = listOf(fallbackUrl),
                        durationMs = 3_000L,
                        connectionsPerUrl = 2,
                        maxTotalStreams = 2,
                        warmupMs = 300L,
                    )
                    directMbps to SpeedTestSource.DIRECT_STREAM_FALLBACK
                } else {
                    0.0 to SpeedTestSource.CLOUDFLARE_FALLBACK
                }
            },
        )
        return result?.downloadMbps
    }

    fun networkSignature(context: Context): String {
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

    private suspend fun httpGetText(url: String): String = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
