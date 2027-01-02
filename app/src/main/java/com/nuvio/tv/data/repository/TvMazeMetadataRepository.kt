package com.nuvio.tv.data.repository

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nuvio.tv.domain.model.MetaCastMember
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class TvMazeShowFallbackData(
    val episodeRatings: Map<Pair<Int, Int>, Double> = emptyMap(),
    val episodeEntries: List<ExternalEpisodeRating> = emptyList(),
    val castMembers: List<MetaCastMember> = emptyList(),
)

internal fun parseTvMazeShowEmbeddedJson(json: String): TvMazeShowFallbackData {
    if (json.isBlank()) return TvMazeShowFallbackData()
    return runCatching {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return TvMazeShowFallbackData()
        val embedded = root.asJsonObject.getAsJsonObjectOrNull("_embedded")
            ?: return TvMazeShowFallbackData()

        val episodeEntries = parseEpisodeEntries(embedded)
        val episodeRatings = episodeEntries
            .mapNotNull { entry -> entry.rating?.let { (entry.season to entry.episode) to it } }
            .toMap()
        val crewMembers = parseCrew(embedded)
        val actorMembers = parseCast(embedded)
        TvMazeShowFallbackData(
            episodeRatings = episodeRatings,
            episodeEntries = episodeEntries,
            castMembers = crewMembers + actorMembers,
        )
    }.getOrDefault(TvMazeShowFallbackData())
}

private fun parseEpisodeEntries(embedded: JsonObject): List<ExternalEpisodeRating> {
    val array = embedded.getAsJsonArrayOrNull("episodes") ?: return emptyList()
    return buildList {
        for (element in array) {
            val obj = element.asJsonObjectOrNull() ?: continue
            val season = obj.getIntOrNull("season") ?: continue
            val number = obj.getIntOrNull("number") ?: continue
            if (season <= 0 || number <= 0) continue
            val average = obj.getAsJsonObjectOrNull("rating")?.getDoubleOrNull("average")
            val validRating = average?.takeIf { it.isFinite() && it > 0.0 } ?: continue
            val airDate = obj.getStringOrNull("airdate")?.trim()?.takeIf { it.isNotEmpty() }
            add(
                ExternalEpisodeRating(
                    season = season,
                    episode = number,
                    airDate = airDate,
                    rating = validRating,
                ),
            )
        }
    }
}

private fun parseCrew(embedded: JsonObject): List<MetaCastMember> {
    val array = embedded.getAsJsonArrayOrNull("crew") ?: return emptyList()
    val seen = mutableSetOf<Pair<String, String>>()
    return buildList {
        for (element in array) {
            val obj = element.asJsonObjectOrNull() ?: continue
            val rawType = obj.getStringOrNull("type")?.trim()?.lowercase(Locale.US) ?: continue
            val mappedRole = when (rawType) {
                "creator", "co-creator" -> "Creator"
                "director" -> "Director"
                "writer" -> "Writer"
                else -> continue
            }
            val person = obj.getAsJsonObjectOrNull("person") ?: continue
            val name = person.getStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val key = mappedRole.lowercase(Locale.US) to name.lowercase(Locale.US)
            if (!seen.add(key)) continue
            add(
                MetaCastMember(
                    name = name,
                    character = mappedRole,
                    photo = extractTvMazePersonPhoto(person),
                ),
            )
        }
    }
}

private fun parseCast(embedded: JsonObject): List<MetaCastMember> {
    val array = embedded.getAsJsonArrayOrNull("cast") ?: return emptyList()
    val seenNames = mutableSetOf<String>()
    return buildList {
        for (element in array) {
            val obj = element.asJsonObjectOrNull() ?: continue
            val person = obj.getAsJsonObjectOrNull("person") ?: continue
            val name = person.getStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!seenNames.add(name.lowercase(Locale.US))) continue
            val characterName = obj.getAsJsonObjectOrNull("character")
                ?.getStringOrNull("name")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            add(
                MetaCastMember(
                    name = name,
                    character = characterName,
                    photo = extractTvMazePersonPhoto(person),
                ),
            )
        }
    }
}

private fun extractTvMazePersonPhoto(person: JsonObject): String? {
    val image = person.getAsJsonObjectOrNull("image") ?: return null
    return image.getStringOrNull("medium")?.trim()?.takeIf { it.isNotEmpty() }
        ?: image.getStringOrNull("original")?.trim()?.takeIf { it.isNotEmpty() }
}

private fun JsonElement?.asJsonObjectOrNull(): JsonObject? =
    if (this != null && isJsonObject) asJsonObject else null

private fun JsonObject.getAsJsonObjectOrNull(key: String): JsonObject? {
    val value = get(key) ?: return null
    return if (value.isJsonObject) value.asJsonObject else null
}

private fun JsonObject.getAsJsonArrayOrNull(key: String) =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray

private fun JsonObject.getStringOrNull(key: String): String? {
    val value = get(key) ?: return null
    return if (value.isJsonPrimitive && value.asJsonPrimitive.isString) value.asString else null
}

private fun JsonObject.getIntOrNull(key: String): Int? {
    val value = get(key) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
    return runCatching { value.asInt }.getOrNull()
}

private fun JsonObject.getLongOrNull(key: String): Long? {
    val value = get(key) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
    return runCatching { value.asLong }.getOrNull()
}

private fun JsonObject.getDoubleOrNull(key: String): Double? {
    val value = get(key) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
    return runCatching { value.asDouble }.getOrNull()
}

/**
 * Keyless public TVMaze API fallback for TV series episode ratings, creators/crew, and cast.
 * Uses a 30-minute in-memory TTL cache and in-flight deduplication per IMDb ID.
 */
@Singleton
class TvMazeMetadataRepository internal constructor(
    private val okHttpClient: OkHttpClient,
    private val baseUrl: String,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(okHttpClient: OkHttpClient) : this(
        okHttpClient = okHttpClient,
        baseUrl = DEFAULT_BASE_URL,
    )

    private data class CacheEntry(
        val data: TvMazeShowFallbackData,
        val expiresAtMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = mutableMapOf<String, Deferred<TvMazeShowFallbackData>>()
    private val inFlightMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal suspend fun getShowFallback(imdbId: String?): TvMazeShowFallbackData {
        val normalizedImdbId = imdbId
            ?.trim()
            ?.substringBefore(':')
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?.lowercase(Locale.US)
            ?: return TvMazeShowFallbackData()

        val now = nowMs()
        cache[normalizedImdbId]?.let { cached ->
            if (cached.expiresAtMs > now) return cached.data
            cache.remove(normalizedImdbId)
        }

        val deferred = inFlightMutex.withLock {
            inFlight[normalizedImdbId] ?: scope.async {
                try {
                    fetchShowFallback(normalizedImdbId).also { result ->
                        cache[normalizedImdbId] = CacheEntry(
                            data = result,
                            expiresAtMs = nowMs() + CACHE_TTL_MS,
                        )
                    }
                } finally {
                    inFlightMutex.withLock {
                        inFlight.remove(normalizedImdbId)
                    }
                }
            }.also { created ->
                inFlight[normalizedImdbId] = created
            }
        }

        return deferred.await()
    }

    private suspend fun fetchShowFallback(imdbId: String): TvMazeShowFallbackData =
        withContext(Dispatchers.IO) {
            val encodedImdb = URLEncoder.encode(imdbId, StandardCharsets.UTF_8.name())
            val showId = lookupShowId(encodedImdb) ?: return@withContext TvMazeShowFallbackData()
            val url = "${baseUrl.trimEnd('/')}/shows/$showId?embed[]=episodes&embed[]=cast&embed[]=crew"
            val body = executeGet(url) ?: return@withContext TvMazeShowFallbackData()
            parseTvMazeShowEmbeddedJson(body)
        }

    private fun lookupShowId(encodedImdb: String): Long? {
        val url = "${baseUrl.trimEnd('/')}/lookup/shows?imdb=$encodedImdb"
        val body = executeGet(url) ?: return null
        return runCatching {
            val element = JsonParser.parseString(body)
            if (!element.isJsonObject) return@runCatching null
            element.asJsonObject.getLongOrNull("id")?.takeIf { it > 0L }
        }.getOrNull()
    }

    private fun executeGet(url: String): String? = runCatching {
        val request = Request.Builder().url(url).get().build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            response.body?.string()?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    companion object {
        internal const val DEFAULT_BASE_URL = "https://api.tvmaze.com"
        private const val CACHE_TTL_MS = 30L * 60L * 1000L
    }
}
