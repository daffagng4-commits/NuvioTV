package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.tmdb.TmdbUserKeyStore
import com.nuvio.tv.data.remote.api.ImdbTapframeApi
import com.nuvio.tv.data.remote.api.SeriesGraphApi
import com.nuvio.tv.data.remote.api.TmdbApi
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal fun mergeEpisodeRatingsPreferAddon(
    addonRatings: Map<Pair<Int, Int>, Double>,
    fallbackRatings: Map<Pair<Int, Int>, Double>,
): Map<Pair<Int, Int>, Double> = fallbackRatings + addonRatings

@Singleton
class ImdbEpisodeRatingsRepository internal constructor(
    private val imdbTapframeApi: ImdbTapframeApi,
    private val seriesGraphApi: SeriesGraphApi,
    private val tmdbApi: TmdbApi,
    private val tvMazeMetadataRepository: TvMazeMetadataRepository,
    private val imdbTapframeBaseUrlProvider: () -> String,
    private val seriesGraphBaseUrlProvider: () -> String,
    private val tmdbApiKeyProvider: () -> String,
    private val tmdbKeyVersionProvider: () -> Long,
) {
    @Inject
    constructor(
        imdbTapframeApi: ImdbTapframeApi,
        seriesGraphApi: SeriesGraphApi,
        tmdbApi: TmdbApi,
        tvMazeMetadataRepository: TvMazeMetadataRepository,
    ) : this(
        imdbTapframeApi = imdbTapframeApi,
        seriesGraphApi = seriesGraphApi,
        tmdbApi = tmdbApi,
        tvMazeMetadataRepository = tvMazeMetadataRepository,
        imdbTapframeBaseUrlProvider = { BuildConfig.IMDB_TAPFRAME_API_BASE_URL },
        seriesGraphBaseUrlProvider = { BuildConfig.IMDB_RATINGS_API_BASE_URL },
        tmdbApiKeyProvider = { TmdbUserKeyStore.effectiveApiKey() },
        tmdbKeyVersionProvider = { TmdbUserKeyStore.keyVersion() },
    )

    private data class CacheEntry(
        val ratings: Map<Pair<Int, Int>, Double>,
        val expiresAtMs: Long,
    )

    private val tag = "ImdbEpisodeRatingsRepo"
    private val cacheTtlMs = 30L * 60L * 1000L
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = mutableMapOf<String, Deferred<Map<Pair<Int, Int>, Double>>>()
    private val inFlightMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun getEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
        seasonNumbers: List<Int> = emptyList(),
    ): Map<Pair<Int, Int>, Double> {
        val normalizedImdbId = imdbId
            ?.trim()
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?.substringBefore(':')
        val normalizedTmdbId = tmdbId?.takeIf { it > 0 }
        if (normalizedImdbId == null && normalizedTmdbId == null) return emptyMap()

        val keyVersion = tmdbKeyVersionProvider()
        val cacheKey = buildString {
            append(
                when {
                    !normalizedImdbId.isNullOrBlank() -> "imdb:$normalizedImdbId"
                    else -> "tmdb:$normalizedTmdbId"
                },
            )
            append(":v$keyVersion")
        }

        val now = System.currentTimeMillis()
        cache[cacheKey]?.let { cached ->
            if (cached.expiresAtMs > now) return cached.ratings
            cache.remove(cacheKey)
        }

        val deferred = inFlightMutex.withLock {
            inFlight[cacheKey] ?: scope.async {
                try {
                    fetchEpisodeRatings(
                        imdbId = normalizedImdbId,
                        tmdbId = normalizedTmdbId,
                        seasonNumbers = seasonNumbers,
                    ).also { result ->
                        cache[cacheKey] = CacheEntry(
                            ratings = result,
                            expiresAtMs = System.currentTimeMillis() + cacheTtlMs,
                        )
                    }
                } finally {
                    inFlightMutex.withLock {
                        inFlight.remove(cacheKey)
                    }
                }
            }.also { created ->
                inFlight[cacheKey] = created
            }
        }

        return deferred.await()
    }

    private suspend fun fetchEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
        seasonNumbers: List<Int>,
    ): Map<Pair<Int, Int>, Double> {
        if (!imdbId.isNullOrBlank() && imdbTapframeBaseUrlProvider().isNotBlank()) {
            val primary = fetchFromImdbTapframe(imdbId)
            if (primary.isNotEmpty()) return primary
            Log.w(tag, "Primary episode ratings empty for imdbId=$imdbId, trying fallback.")
        }

        if (tmdbId != null && tmdbId > 0 && seriesGraphBaseUrlProvider().isNotBlank()) {
            val seriesGraph = fetchFromSeriesGraph(tmdbId)
            if (seriesGraph.isNotEmpty()) return seriesGraph
        }

        val tmdbApiKey = tmdbApiKeyProvider().trim()
        if (tmdbId != null && tmdbId > 0 && tmdbApiKey.isNotEmpty()) {
            val tmdbRatings = fetchFromTmdbSeasons(tmdbId, tmdbApiKey, seasonNumbers)
            if (tmdbRatings.isNotEmpty()) return tmdbRatings
        }

        if (!imdbId.isNullOrBlank()) {
            return tvMazeMetadataRepository.getShowFallback(imdbId).episodeRatings
        }

        return emptyMap()
    }

    private suspend fun fetchFromImdbTapframe(imdbId: String): Map<Pair<Int, Int>, Double> {
        return try {
            val response = imdbTapframeApi.getSeasonRatings(imdbId)
            if (!response.isSuccessful) {
                Log.w(tag, "Failed primary season ratings for imdbId=$imdbId (${response.code()})")
                return emptyMap()
            }
            toRatingsMap(response.body().orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "Error fetching primary season ratings for imdbId=$imdbId", e)
            emptyMap()
        }
    }

    private suspend fun fetchFromSeriesGraph(tmdbId: Int): Map<Pair<Int, Int>, Double> {
        return try {
            val response = seriesGraphApi.getSeasonRatings(tmdbId)
            if (!response.isSuccessful) {
                Log.w(tag, "Failed fallback season ratings for tmdbId=$tmdbId (${response.code()})")
                return emptyMap()
            }
            toRatingsMap(response.body().orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "Error fetching fallback season ratings for tmdbId=$tmdbId", e)
            emptyMap()
        }
    }

    private suspend fun fetchFromTmdbSeasons(
        tmdbId: Int,
        apiKey: String,
        requestedSeasons: List<Int>,
    ): Map<Pair<Int, Int>, Double> {
        val seasons = requestedSeasons
            .filter { it > 0 }
            .distinct()
            .sorted()
            .ifEmpty {
                runCatching {
                    tmdbApi.getTvDetails(tmdbId, apiKey).body()
                        ?.seasons.orEmpty()
                        .mapNotNull { it.seasonNumber?.takeIf { s -> s > 0 } }
                        .distinct()
                        .sorted()
                }.getOrDefault(emptyList())
            }
        if (seasons.isEmpty()) return emptyMap()

        return try {
            val semaphore = Semaphore(TMDB_SEASON_REQUEST_CONCURRENCY)
            val perSeason = coroutineScope {
                seasons.map { season ->
                    async {
                        semaphore.withPermit {
                            try {
                                val episodes = tmdbApi.getTvSeasonDetails(tmdbId, season, apiKey)
                                    .body()?.episodes.orEmpty()
                                buildMap<Pair<Int, Int>, Double> {
                                    episodes.forEach { episode ->
                                        val epNum = episode.episodeNumber ?: return@forEach
                                        val vote = episode.voteAverage ?: return@forEach
                                        if (epNum > 0 && vote.isFinite() && vote > 0.0) {
                                            put(season to epNum, vote)
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(tag, "Error fetching TMDB ratings for tmdbId=$tmdbId season=$season", e)
                                emptyMap()
                            }
                        }
                    }
                }.awaitAll()
            }
            buildMap { perSeason.forEach(::putAll) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "Error fetching TMDB episode ratings for tmdbId=$tmdbId", e)
            emptyMap()
        }
    }

    private fun toRatingsMap(
        payload: List<com.nuvio.tv.data.remote.api.SeriesGraphSeasonRatingsDto>,
    ): Map<Pair<Int, Int>, Double> {
        return buildMap {
            payload.forEach { season ->
                season.episodes.orEmpty().forEach { episode ->
                    val seasonNumber = episode.seasonNumber ?: return@forEach
                    val episodeNumber = episode.episodeNumber ?: return@forEach
                    val voteAverage = episode.voteAverage ?: return@forEach
                    put(seasonNumber to episodeNumber, voteAverage)
                }
            }
        }
    }

    private companion object {
        const val TMDB_SEASON_REQUEST_CONCURRENCY = 4
    }
}
