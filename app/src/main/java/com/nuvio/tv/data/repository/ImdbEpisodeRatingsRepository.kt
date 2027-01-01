package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.tmdb.TmdbUserKeyStore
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
    private val seriesGraphApi: SeriesGraphApi,
    private val tmdbApi: TmdbApi,
    private val tvMazeMetadataRepository: TvMazeMetadataRepository,
    private val seriesGraphBaseUrlProvider: () -> String,
    private val tmdbApiKeyProvider: () -> String,
    private val tmdbKeyVersionProvider: () -> Long,
) {
    @Inject
    constructor(
        seriesGraphApi: SeriesGraphApi,
        tmdbApi: TmdbApi,
        tvMazeMetadataRepository: TvMazeMetadataRepository,
    ) : this(
        seriesGraphApi = seriesGraphApi,
        tmdbApi = tmdbApi,
        tvMazeMetadataRepository = tvMazeMetadataRepository,
        seriesGraphBaseUrlProvider = { BuildConfig.IMDB_RATINGS_API_BASE_URL },
        tmdbApiKeyProvider = { TmdbUserKeyStore.effectiveApiKey() },
        tmdbKeyVersionProvider = { TmdbUserKeyStore.keyVersion() },
    )

    private data class CacheEntry(
        val episodes: List<ExternalEpisodeRating>,
        val expiresAtMs: Long,
    )

    private val tag = "ImdbEpisodeRatingsRepo"
    private val cacheTtlMs = 30L * 60L * 1000L
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = mutableMapOf<String, Deferred<List<ExternalEpisodeRating>>>()
    private val inFlightMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal suspend fun getEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
        addonEpisodes: List<AddonEpisodeAirDate>,
    ): Map<Pair<Int, Int>, Double> {
        val seasonNumbers = addonEpisodes.mapNotNull { it.season }.filter { it > 0 }.distinct().sorted()
        return alignEpisodeRatings(addonEpisodes, getExternalEpisodes(imdbId, tmdbId, seasonNumbers))
    }

    private suspend fun getExternalEpisodes(
        imdbId: String?,
        tmdbId: Int?,
        seasonNumbers: List<Int>,
    ): List<ExternalEpisodeRating> {
        val normalizedImdbId = imdbId
            ?.trim()
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?.substringBefore(':')
        val normalizedTmdbId = tmdbId?.takeIf { it > 0 }
        if (normalizedImdbId == null && normalizedTmdbId == null) return emptyList()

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
            if (cached.expiresAtMs > now) return cached.episodes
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
                            episodes = result,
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
    ): List<ExternalEpisodeRating> {
        if (tmdbId != null && tmdbId > 0 && seriesGraphBaseUrlProvider().isNotBlank()) {
            val seriesGraph = fetchFromSeriesGraph(tmdbId)
            if (seriesGraph.isNotEmpty()) return seriesGraph
        }

        val tmdbApiKey = tmdbApiKeyProvider().trim()
        if (tmdbId != null && tmdbId > 0 && tmdbApiKey.isNotEmpty()) {
            val tmdbEpisodes = fetchFromTmdbSeasons(tmdbId, tmdbApiKey, seasonNumbers)
            if (tmdbEpisodes.isNotEmpty()) return tmdbEpisodes
        }

        if (!imdbId.isNullOrBlank()) {
            return tvMazeMetadataRepository.getShowFallback(imdbId).episodeEntries
        }

        return emptyList()
    }

    private suspend fun fetchFromSeriesGraph(tmdbId: Int): List<ExternalEpisodeRating> {
        return try {
            val response = seriesGraphApi.getSeasonRatings(tmdbId)
            if (!response.isSuccessful) {
                Log.w(tag, "Failed fallback season ratings for tmdbId=$tmdbId (${response.code()})")
                return emptyList()
            }
            toEpisodeRatings(response.body().orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "Error fetching fallback season ratings for tmdbId=$tmdbId", e)
            emptyList()
        }
    }

    private suspend fun fetchFromTmdbSeasons(
        tmdbId: Int,
        apiKey: String,
        requestedSeasons: List<Int>,
    ): List<ExternalEpisodeRating> {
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
        if (seasons.isEmpty()) return emptyList()

        return try {
            val semaphore = Semaphore(TMDB_SEASON_REQUEST_CONCURRENCY)
            coroutineScope {
                seasons.map { season ->
                    async {
                        semaphore.withPermit {
                            try {
                                tmdbApi.getTvSeasonDetails(tmdbId, season, apiKey)
                                    .body()?.episodes.orEmpty()
                                    .mapNotNull { episode ->
                                        val epNum = episode.episodeNumber?.takeIf { it > 0 }
                                            ?: return@mapNotNull null
                                        val vote = episode.voteAverage?.takeIf { it.isFinite() && it > 0.0 }
                                            ?: return@mapNotNull null
                                        ExternalEpisodeRating(
                                            season = season,
                                            episode = epNum,
                                            airDate = episode.airDate,
                                            rating = vote,
                                        )
                                    }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(tag, "Error fetching TMDB ratings for tmdbId=$tmdbId season=$season", e)
                                emptyList()
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "Error fetching TMDB episode ratings for tmdbId=$tmdbId", e)
            emptyList()
        }
    }

    private fun toEpisodeRatings(
        payload: List<com.nuvio.tv.data.remote.api.SeriesGraphSeasonRatingsDto>,
    ): List<ExternalEpisodeRating> {
        return payload.flatMap { season ->
            season.episodes.orEmpty().mapNotNull { episode ->
                ExternalEpisodeRating(
                    season = episode.seasonNumber ?: return@mapNotNull null,
                    episode = episode.episodeNumber ?: return@mapNotNull null,
                    airDate = episode.airDate,
                    rating = episode.voteAverage,
                )
            }
        }
    }

    private companion object {
        const val TMDB_SEASON_REQUEST_CONCURRENCY = 4
    }
}
