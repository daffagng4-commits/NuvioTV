package com.nuvio.tv.data.repository

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvMazeMetadataRepositoryTest {

    @Test
    fun parseEmbeddedJsonExtractsRatingsCrewAndDeduplicatedCastWithPhotos() {
        val json = """
            {
              "id": 82,
              "name": "Game of Thrones",
              "_embedded": {
                "episodes": [
                  { "season": 1, "number": 1, "rating": { "average": 8.9 } },
                  { "season": 1, "number": 2, "rating": { "average": null } },
                  { "season": 1, "number": 3, "rating": { "average": 0.0 } },
                  { "season": 0, "number": 1, "rating": { "average": 9.5 } },
                  { "season": 1, "number": 4, "rating": { "average": 8.6 } }
                ],
                "crew": [
                  {
                    "type": "Creator",
                    "person": { "name": "David Benioff", "image": { "medium": "https://img/benioff.jpg", "original": "https://img/benioff-orig.jpg" } }
                  },
                  {
                    "type": "Co-Creator",
                    "person": { "name": "D. B. Weiss", "image": { "original": "https://img/weiss-orig.jpg" } }
                  },
                  {
                    "type": "Creator",
                    "person": { "name": "David Benioff", "image": null }
                  },
                  {
                    "type": "Executive Producer",
                    "person": { "name": "Ignored Producer", "image": null }
                  },
                  {
                    "type": "Director",
                    "person": { "name": "Tim Van Patten", "image": { "medium": "https://img/tim.jpg" } }
                  },
                  {
                    "type": "Writer",
                    "person": { "name": "Bryan Cogman", "image": null }
                  }
                ],
                "cast": [
                  {
                    "person": { "name": "Sean Bean", "image": { "medium": "https://img/bean.jpg" } },
                    "character": { "name": "Eddard Stark" }
                  },
                  {
                    "person": { "name": "Sean Bean", "image": null },
                    "character": { "name": "Duplicate Entry" }
                  },
                  {
                    "person": { "name": "Emilia Clarke", "image": { "original": "https://img/clarke-orig.jpg" } },
                    "character": { "name": "Daenerys Targaryen" }
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = parseTvMazeShowEmbeddedJson(json)
        assertEquals(mapOf((1 to 1) to 8.9, (1 to 4) to 8.6), parsed.episodeRatings)

        assertEquals(6, parsed.castMembers.size)
        assertEquals("David Benioff", parsed.castMembers[0].name)
        assertEquals("Creator", parsed.castMembers[0].character)
        assertEquals("https://img/benioff.jpg", parsed.castMembers[0].photo)

        assertEquals("D. B. Weiss", parsed.castMembers[1].name)
        assertEquals("Creator", parsed.castMembers[1].character)
        assertEquals("https://img/weiss-orig.jpg", parsed.castMembers[1].photo)

        assertEquals("Tim Van Patten", parsed.castMembers[2].name)
        assertEquals("Director", parsed.castMembers[2].character)

        assertEquals("Bryan Cogman", parsed.castMembers[3].name)
        assertEquals("Writer", parsed.castMembers[3].character)

        assertEquals("Sean Bean", parsed.castMembers[4].name)
        assertEquals("Eddard Stark", parsed.castMembers[4].character)
        assertEquals("https://img/bean.jpg", parsed.castMembers[4].photo)

        assertEquals("Emilia Clarke", parsed.castMembers[5].name)
        assertEquals("Daenerys Targaryen", parsed.castMembers[5].character)
        assertEquals("https://img/clarke-orig.jpg", parsed.castMembers[5].photo)
    }

    @Test
    fun parseMalformedAndEmptyJsonReturnsEmptySafely() {
        val empty1 = parseTvMazeShowEmbeddedJson("")
        val empty2 = parseTvMazeShowEmbeddedJson("{not-json")
        val empty3 = parseTvMazeShowEmbeddedJson("[]")
        assertTrue(empty1.episodeRatings.isEmpty() && empty1.castMembers.isEmpty())
        assertTrue(empty2.episodeRatings.isEmpty() && empty2.castMembers.isEmpty())
        assertTrue(empty3.episodeRatings.isEmpty() && empty3.castMembers.isEmpty())
    }

    @Test
    fun repositoryFetchesLookupThenEmbeddedShowAndCachesByImdbId() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":82}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "id": 82,
                      "_embedded": {
                        "episodes": [{"season": 1, "number": 1, "rating": {"average": 9.1}}],
                        "cast": [{"person": {"name": "Peter Dinklage"}, "character": {"name": "Tyrion Lannister"}}],
                        "crew": []
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val repo = TvMazeMetadataRepository(
                okHttpClient = OkHttpClient(),
                baseUrl = server.url("/").toString(),
            )

            val first = repo.getShowFallback("tt0944947")
            val second = repo.getShowFallback("TT0944947:1:1")

            assertEquals(mapOf((1 to 1) to 9.1), first.episodeRatings)
            assertEquals("Peter Dinklage", first.castMembers.first().name)
            assertEquals(first, second)
            assertEquals("Expected 2 HTTP calls (lookup + embedded show), cached on 2nd call", 2, server.requestCount)
            assertEquals("/lookup/shows?imdb=tt0944947", server.takeRequest().path)
            assertEquals(
                "/shows/82?embed[]=episodes&embed[]=cast&embed[]=crew",
                server.takeRequest().path,
            )
        } finally {
            server.shutdown()
        }
    }
}
