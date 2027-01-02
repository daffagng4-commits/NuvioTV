package com.nuvio.tv.core.iptv

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

@Singleton
class XtreamRepository internal constructor(
    okHttpClient: OkHttpClient,
    private val credentialsProvider: () -> XtreamCredentials?,
) {
    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        accountStore: XtreamAccountStore,
    ) : this(
        okHttpClient = okHttpClient,
        credentialsProvider = { accountStore.currentCredentials() },
    )

    private val client: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val shortEpgClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    private val cacheLock = Any()
    private var cachedCategories: List<XtreamLiveCategory>? = null
    private val categoryChannelCache = object : LinkedHashMap<String, List<XtreamLiveChannel>>(
        4,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<XtreamLiveChannel>>?,
        ): Boolean = size > MAX_CACHED_CATEGORIES
    }
    private val shortEpgCache = object : LinkedHashMap<Int, CachedShortEpg>(
        24,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Int, CachedShortEpg>?,
        ): Boolean = size > MAX_CACHED_SHORT_EPG
    }

    suspend fun verifyAccount(credentials: XtreamCredentials): XtreamVerifyResult =
        withContext(Dispatchers.IO) {
            val url = try {
                XtreamUrlBuilder.buildPlayerApiUrl(credentials)
            } catch (e: Exception) {
                return@withContext XtreamVerifyResult.Failure(
                    XtreamUrlBuilder.redactForLog(e.message ?: "URL server Xtream tidak valid."),
                )
            }

            val bodyResult = executeGet(url)
            val body = bodyResult.getOrElse { error ->
                val httpCode = (error as? XtreamHttpException)?.code
                return@withContext XtreamVerifyResult.Failure(
                    message = XtreamUrlBuilder.redactForLog(error.message ?: "Gagal terhubung ke server Xtream."),
                    httpCode = httpCode,
                )
            }

            parseVerifyResponse(body)
        }

    suspend fun getLiveCategories(forceRefresh: Boolean = false): Result<List<XtreamLiveCategory>> =
        withContext(Dispatchers.IO) {
            val credentials = credentialsProvider()
                ?: return@withContext Result.failure(IllegalStateException("Akun IPTV Lite belum dikonfigurasi."))

            if (!forceRefresh) {
                synchronized(cacheLock) {
                    cachedCategories?.let { return@withContext Result.success(it) }
                }
            }

            val url = XtreamUrlBuilder.buildPlayerApiUrl(
                credentials = credentials,
                action = ACTION_GET_LIVE_CATEGORIES,
            )
            val body = executeGet(url).getOrElse { return@withContext Result.failure(it) }
            val parsed = parseCategories(body)
            synchronized(cacheLock) {
                cachedCategories = parsed
            }
            Result.success(parsed)
        }

    suspend fun getLiveChannelsByCategory(
        categoryId: String,
        forceRefresh: Boolean = false,
    ): Result<List<XtreamLiveChannel>> = withContext(Dispatchers.IO) {
        val credentials = credentialsProvider()
            ?: return@withContext Result.failure(IllegalStateException("Akun IPTV Lite belum dikonfigurasi."))

        if (!forceRefresh) {
            synchronized(cacheLock) {
                categoryChannelCache[categoryId]?.let { return@withContext Result.success(it) }
            }
        }

        val url = XtreamUrlBuilder.buildPlayerApiUrl(
            credentials = credentials,
            action = ACTION_GET_LIVE_STREAMS,
            categoryId = categoryId,
        )
        val body = executeGet(url).getOrElse { return@withContext Result.failure(it) }
        val parsed = parseChannels(body, categoryId)
        synchronized(cacheLock) {
            categoryChannelCache[categoryId] = parsed
        }
        Result.success(parsed)
    }

    fun buildPlaybackUrl(
        streamId: Int,
        formatOverride: XtreamStreamFormat? = null,
    ): String? {
        val credentials = credentialsProvider() ?: return null
        return runCatching {
            XtreamUrlBuilder.buildLiveStreamUrl(
                credentials = credentials,
                streamId = streamId,
                format = formatOverride ?: credentials.preferredFormat,
            )
        }.getOrNull()
    }

    suspend fun getShortEpg(
        streamId: Int,
        limit: Int = 2,
        nowMs: Long = System.currentTimeMillis(),
    ): XtreamShortEpgSummary = withContext(Dispatchers.IO) {
        if (streamId <= 0) return@withContext XtreamShortEpgSummary()
        val credentials = credentialsProvider() ?: return@withContext XtreamShortEpgSummary()

        synchronized(cacheLock) {
            val cached = shortEpgCache[streamId]
            if (cached != null && (nowMs - cached.fetchedAtMs) in 0L..SHORT_EPG_TTL_MS) {
                return@withContext cached.summary
            }
        }

        val url = runCatching {
            XtreamUrlBuilder.buildPlayerApiUrl(
                credentials = credentials,
                action = ACTION_GET_SHORT_EPG,
                streamId = streamId,
                limit = limit.coerceIn(1, 4),
            )
        }.getOrNull() ?: return@withContext XtreamShortEpgSummary()

        val body = executeGet(url, httpClient = shortEpgClient).getOrNull()
            ?: return@withContext XtreamShortEpgSummary()
        val parsed = XtreamShortEpgParser.parse(body, nowEpochSec = nowMs / 1000L)
        synchronized(cacheLock) {
            shortEpgCache[streamId] = CachedShortEpg(summary = parsed, fetchedAtMs = nowMs)
        }
        parsed
    }

    fun clearCaches() {
        synchronized(cacheLock) {
            cachedCategories = null
            categoryChannelCache.clear()
            shortEpgCache.clear()
        }
    }

    internal fun cachedCategoryIdsSnapshot(): List<String> = synchronized(cacheLock) {
        categoryChannelCache.keys.toList()
    }

    internal fun cachedShortEpgIdsSnapshot(): List<Int> = synchronized(cacheLock) {
        shortEpgCache.keys.toList()
    }

    private fun executeGet(url: String, httpClient: OkHttpClient = client): Result<String> {
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(
                        XtreamHttpException(
                            code = response.code,
                            message = "HTTP ${response.code}",
                        ),
                    )
                }
                val text = response.body?.string().orEmpty()
                Result.success(text)
            }
        } catch (e: Exception) {
            val safeMessage = XtreamUrlBuilder.redactForLog(e.message ?: e.javaClass.simpleName)
            Result.failure(IOException(safeMessage))
        }
    }

    private fun parseVerifyResponse(rawJson: String): XtreamVerifyResult {
        return try {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) {
                return XtreamVerifyResult.Failure("Respons server bukan JSON yang valid.")
            }
            val userInfo = root.asJsonObject.getAsJsonObject("user_info")
                ?: return XtreamVerifyResult.Failure("Data user_info tidak ditemukan di respons server.")

            val auth = userInfo.optInt("auth") ?: 0
            if (auth != 1) {
                val message = userInfo.optString("message") ?: "Username atau password ditolak server."
                return XtreamVerifyResult.Failure(XtreamUrlBuilder.redactForLog(message), httpCode = 401)
            }

            val status = userInfo.optString("status") ?: "Unknown"
            val expDate = userInfo.optString("exp_date")?.takeIf { it.isNotBlank() && it != "null" }
            val activeCons = userInfo.optInt("active_cons")
            val maxConnections = userInfo.optInt("max_connections")
            val isTrial = (userInfo.optInt("is_trial") ?: 0) == 1
            val allowedFormats = runCatching {
                userInfo.getAsJsonArray("allowed_output_formats")
                    ?.mapNotNull { it.takeIf { el -> el.isJsonPrimitive }?.asString }
                    .orEmpty()
            }.getOrDefault(emptyList())

            XtreamVerifyResult.Success(
                XtreamAccountInfo(
                    status = status,
                    expDate = expDate,
                    activeCons = activeCons,
                    maxConnections = maxConnections,
                    isTrial = isTrial,
                    allowedOutputFormats = allowedFormats,
                ),
            )
        } catch (e: Exception) {
            XtreamVerifyResult.Failure(
                XtreamUrlBuilder.redactForLog("Gagal membaca respons akun: ${e.javaClass.simpleName}"),
            )
        }
    }

    private fun parseCategories(rawJson: String): List<XtreamLiveCategory> {
        return runCatching {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonArray) return@runCatching emptyList()
            root.asJsonArray.mapNotNull { element ->
                if (!element.isJsonObject) return@mapNotNull null
                val obj = element.asJsonObject
                val id = obj.optString("category_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = obj.optString("category_name")?.takeIf { it.isNotBlank() } ?: "Kategori $id"
                XtreamLiveCategory(categoryId = id, categoryName = name)
            }
        }.getOrDefault(emptyList())
    }

    private fun parseChannels(rawJson: String, fallbackCategoryId: String): List<XtreamLiveChannel> {
        return runCatching {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonArray) return@runCatching emptyList()
            root.asJsonArray.mapNotNull { element ->
                if (!element.isJsonObject) return@mapNotNull null
                val obj = element.asJsonObject
                val streamId = obj.optInt("stream_id") ?: return@mapNotNull null
                if (streamId <= 0) return@mapNotNull null
                val name = obj.optString("name")?.takeIf { it.isNotBlank() } ?: "Channel $streamId"
                val categoryId = obj.optString("category_id")?.takeIf { it.isNotBlank() } ?: fallbackCategoryId
                val icon = obj.optString("stream_icon")?.takeIf { it.isNotBlank() && it != "null" }
                val num = obj.optInt("num")
                XtreamLiveChannel(
                    streamId = streamId,
                    name = name,
                    categoryId = categoryId,
                    streamIcon = icon,
                    num = num,
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun JsonObject.optString(key: String): String? {
        val el: JsonElement = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()?.trim()
    }

    private fun JsonObject.optInt(key: String): Int? {
        val raw = optString(key) ?: return null
        return raw.toIntOrNull()
    }

    private class XtreamHttpException(
        val code: Int,
        message: String,
    ) : IOException(message)

    private data class CachedShortEpg(
        val summary: XtreamShortEpgSummary,
        val fetchedAtMs: Long,
    )

    companion object {
        const val MAX_CACHED_CATEGORIES = 3
        const val MAX_CACHED_SHORT_EPG = 20
        const val SHORT_EPG_TTL_MS = 3L * 60_000L
        const val ACTION_GET_LIVE_CATEGORIES = "get_live_categories"
        const val ACTION_GET_LIVE_STREAMS = "get_live_streams"
        const val ACTION_GET_SHORT_EPG = "get_short_epg"

        fun filterChannelsInMemory(
            channels: List<XtreamLiveChannel>,
            query: String,
        ): List<XtreamLiveChannel> {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return channels
            return channels.filter { it.name.contains(trimmed, ignoreCase = true) }
        }
    }
}
