package com.nuvio.tv.data.repository

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.AnimeSkipSettingsDataStore
import com.nuvio.tv.data.remote.api.AniSkipApi
import com.nuvio.tv.data.remote.api.AniSkipInterval
import com.nuvio.tv.data.remote.api.AniSkipResponse
import com.nuvio.tv.data.remote.api.AniSkipResult
import com.nuvio.tv.data.remote.api.AnimeSkipApi
import com.nuvio.tv.data.remote.api.DEFAULT_PUBLIC_INTRODB_API_URL
import com.nuvio.tv.data.remote.api.IntroDbApi
import com.nuvio.tv.data.remote.api.IntroDbSegmentsResponse
import com.nuvio.tv.data.remote.api.resolveIntroDbBaseUrl
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class IntroDbSkipConfigTest {

    @Test
    fun resolveIntroDbBaseUrlFallsBackToPublicEndpointAndEnsuresTrailingSlash() {
        assertEquals(DEFAULT_PUBLIC_INTRODB_API_URL, resolveIntroDbBaseUrl(""))
        assertEquals(DEFAULT_PUBLIC_INTRODB_API_URL, resolveIntroDbBaseUrl("   "))
        assertEquals(DEFAULT_PUBLIC_INTRODB_API_URL, resolveIntroDbBaseUrl(null))
        assertEquals(
            "https://custom.introdb.example/",
            resolveIntroDbBaseUrl("https://custom.introdb.example"),
        )
        assertEquals(
            "https://custom.introdb.example/",
            resolveIntroDbBaseUrl("https://custom.introdb.example/"),
        )
    }

    @Test
    fun parsesThe100S1E8IntroDbResponseToTvAndMovieSkipIntervals() {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter(IntroDbSegmentsResponse::class.java)
        val tvJson = """
            {
              "imdb_id": "tt2661044",
              "season": 1,
              "episode": 8,
              "intro": { "start_sec": 0.0, "end_sec": 39.01, "confidence": 0.95 },
              "recap": { "start_sec": 0.0, "end_sec": 75.0, "confidence": 0.9 },
              "outro": { "start_ms": 2480000, "end_ms": 2540000, "confidence": 0.9 }
            }
        """.trimIndent()

        val tvIntervals = adapter.fromJson(tvJson)!!.toSkipIntervals(movie = false)
        assertEquals(
            listOf(
                SkipInterval(0.0, 39.01, "intro", "introdb"),
                SkipInterval(0.0, 75.0, "recap", "introdb"),
                SkipInterval(2480.0, 2540.0, "outro", "introdb"),
            ),
            tvIntervals,
        )

        val movieJson = """
            {
              "imdb_id": "tt0816692",
              "is_movie": true,
              "outro": { "start_sec": 9600.0, "end_sec": 10100.0 },
              "post_credits": { "start_sec": 9900.0, "end_sec": 10020.0 }
            }
        """.trimIndent()
        val movieIntervals = adapter.fromJson(movieJson)!!.toSkipIntervals(movie = true)
        assertEquals(
            listOf(
                SkipInterval(9600.0, 9900.0, "movie-credits", "introdb"),
                SkipInterval(9900.0, 10020.0, "post-credits", "introdb"),
            ),
            movieIntervals,
        )
    }

    @Test
    fun repositoryIsFailSilentWhenIntroDbThrowsOrReturns429AndKeepsAniSkipFallback() = runTest {
        val introDbApi = mockk<IntroDbApi>()
        val aniSkipApi = mockk<AniSkipApi>()
        val animeSkipApi = mockk<AnimeSkipApi>(relaxed = true)
        val simklResolver = mockk<SimklIdResolver>()
        val animeSkipSettings = mockk<AnimeSkipSettingsDataStore>()
        val tmdbService = mockk<TmdbService>(relaxed = true)

        every { animeSkipSettings.clientId } returns flowOf("")
        every { animeSkipSettings.enabled } returns flowOf(false)
        coEvery { simklResolver.resolveIdsForImdbEpisode("tt2661044", 1, 8) } returns SimklIdResolver.ResolvedIds(
            simklId = 100L,
            type = "show",
            mal = "999",
            anilist = null,
            imdb = "tt2661044",
        )
        coEvery { simklResolver.getEpisodeMapping(100L, "show") } returns emptyList()
        coEvery { aniSkipApi.getSkipTimes("999", 8, any(), any()) } returns Response.success(
            AniSkipResponse(
                found = true,
                results = listOf(
                    AniSkipResult(
                        interval = AniSkipInterval(10.0, 95.0),
                        skipType = "op",
                    ),
                ),
            ),
        )

        // Case 1: IntroDB throws IOException
        coEvery { introDbApi.getSegments("tt2661044", 1, 8, null) } throws IOException("timeout")
        val repo1 = SkipIntroRepository(
            introDbApi = introDbApi,
            aniSkipApi = aniSkipApi,
            animeSkipApi = animeSkipApi,
            simklResolver = simklResolver,
            animeSkipSettingsDataStore = animeSkipSettings,
            tmdbService = tmdbService,
            introDbBaseUrl = DEFAULT_PUBLIC_INTRODB_API_URL,
        )
        val result1 = repo1.getSkipIntervals("tt2661044", 1, 8)
        assertEquals(listOf(SkipInterval(10.0, 95.0, "op", "aniskip")), result1)

        // Case 2: IntroDB returns HTTP 429 on movie endpoint
        coEvery { introDbApi.getSegments("tt0816692", null, null, true) } returns Response.error(
            429,
            "rate limited".toResponseBody("text/plain".toMediaType()),
        )
        val result2 = repo1.getMovieSkipIntervals("tt0816692")
        assertTrue(result2.isEmpty())
    }
}
