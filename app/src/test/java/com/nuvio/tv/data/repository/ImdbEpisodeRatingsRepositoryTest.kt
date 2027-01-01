package com.nuvio.tv.data.repository

import com.nuvio.tv.data.remote.api.ImdbTapframeApi
import com.nuvio.tv.data.remote.api.SeriesGraphApi
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbEpisode
import com.nuvio.tv.data.remote.api.TmdbSeasonResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

class ImdbEpisodeRatingsRepositoryTest {

    @Test
    fun skipsBlankBaseUrlLocalhostCallsAndFallsBackToTvMaze() = runTest {
        val tapframe = mockk<ImdbTapframeApi>(relaxed = true)
        val seriesGraph = mockk<SeriesGraphApi>(relaxed = true)
        val tmdbApi = mockk<TmdbApi>(relaxed = true)
        val tvMaze = mockk<TvMazeMetadataRepository>()
        coEvery { tvMaze.getShowFallback("tt0944947") } returns TvMazeShowFallbackData(
            episodeRatings = mapOf((1 to 1) to 8.9, (1 to 2) to 8.6),
        )

        val repo = ImdbEpisodeRatingsRepository(
            imdbTapframeApi = tapframe,
            seriesGraphApi = seriesGraph,
            tmdbApi = tmdbApi,
            tvMazeMetadataRepository = tvMaze,
            imdbTapframeBaseUrlProvider = { "" },
            seriesGraphBaseUrlProvider = { "" },
            tmdbApiKeyProvider = { "" },
            tmdbKeyVersionProvider = { 0L },
        )

        val result = repo.getEpisodeRatings(imdbId = "tt0944947", tmdbId = 1399, seasonNumbers = listOf(1))
        assertEquals(mapOf((1 to 1) to 8.9, (1 to 2) to 8.6), result)
        coVerify(exactly = 0) { tapframe.getSeasonRatings(any()) }
        coVerify(exactly = 0) { seriesGraph.getSeasonRatings(any()) }
        coVerify(exactly = 0) { tmdbApi.getTvSeasonDetails(any(), any(), any(), any()) }
        coVerify(exactly = 1) { tvMaze.getShowFallback("tt0944947") }
    }

    @Test
    fun usesTmdbSeasonRatingsBeforeTvMazeWhenUserKeyIsConfigured() = runTest {
        val tapframe = mockk<ImdbTapframeApi>(relaxed = true)
        val seriesGraph = mockk<SeriesGraphApi>(relaxed = true)
        val tmdbApi = mockk<TmdbApi>()
        val tvMaze = mockk<TvMazeMetadataRepository>(relaxed = true)
        coEvery { tmdbApi.getTvSeasonDetails(1399, 1, "VALID_TEST_KEY_1234", null) } returns Response.success(
            TmdbSeasonResponse(
                seasonNumber = 1,
                episodes = listOf(
                    TmdbEpisode(episodeNumber = 1, voteAverage = 8.7),
                    TmdbEpisode(episodeNumber = 2, voteAverage = 0.0),
                    TmdbEpisode(episodeNumber = 3, voteAverage = null),
                ),
            ),
        )

        val repo = ImdbEpisodeRatingsRepository(
            imdbTapframeApi = tapframe,
            seriesGraphApi = seriesGraph,
            tmdbApi = tmdbApi,
            tvMazeMetadataRepository = tvMaze,
            imdbTapframeBaseUrlProvider = { "" },
            seriesGraphBaseUrlProvider = { "" },
            tmdbApiKeyProvider = { "VALID_TEST_KEY_1234" },
            tmdbKeyVersionProvider = { 1L },
        )

        val result = repo.getEpisodeRatings(imdbId = "tt0944947", tmdbId = 1399, seasonNumbers = listOf(1))
        assertEquals(mapOf((1 to 1) to 8.7), result)
        coVerify(exactly = 0) { tvMaze.getShowFallback(any()) }
    }

    @Test
    fun mergeEpisodeRatingsPreferAddonKeepsAddonValueAndFillsMissingFromFallback() {
        val addon = mapOf((1 to 1) to 9.4)
        val fallback = mapOf((1 to 1) to 8.1, (1 to 2) to 8.8)

        val merged = mergeEpisodeRatingsPreferAddon(
            addonRatings = addon,
            fallbackRatings = fallback,
        )
        assertEquals(mapOf((1 to 1) to 9.4, (1 to 2) to 8.8), merged)
    }
}
