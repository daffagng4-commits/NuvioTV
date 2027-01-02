package com.nuvio.tv.ui.screens.player.subtranslate

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiSubtitleTranslatorTest {

    @Test
    fun translatesBatchViaHeaderKeyPreservingTagsAndNewlines() = runBlocking {
        MockWebServer().use { server ->
            val responseJson = """
                {
                  "candidates": [{
                    "content": {
                      "parts": [{
                        "text": "[{\"i\":0,\"t\":\"<i>Halo dunia</i>\"},{\"i\":1,\"t\":\"Baris satu\\nBaris dua\"}]"
                      }]
                    }
                  }]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

            val fakeTestKey = "TEST_KEY_PLACEHOLDER_0123456789"
            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { fakeTestKey },
                baseUrl = server.url("/").toString(),
            )
            val result = translator.translateBatch(
                sourceLanguage = "en",
                items = listOf(
                    0 to "<i>Hello world</i>",
                    1 to "Line one\nLine two",
                ),
            )
            val req = server.takeRequest()
            assertEquals(fakeTestKey, req.getHeader("x-goog-api-key"))
            assertFalse("API key must NEVER be in URL query", req.path.orEmpty().contains("key="))
            assertTrue(req.path.orEmpty().contains("gemini-2.5-flash-lite:generateContent"))

            assertTrue(result is BatchTranslateResult.Success)
            val success = result as BatchTranslateResult.Success
            assertEquals(TranslateEngineKind.GEMINI, success.engine)
            assertEquals("<i>Halo dunia</i>", success.translations[0])
            assertEquals("Baris satu\nBaris dua", success.translations[1])
        }
    }

    @Test
    fun fallsBackToSecondaryModelOn404() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"[{\"i\":0,\"t\":\"Ya\"}]"}]}}]}""",
                ),
            )

            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { "TEST_KEY_PLACEHOLDER_0123456789" },
                baseUrl = server.url("/").toString(),
            )
            val result = translator.translateBatch("en", listOf(0 to "Yes"))
            assertTrue(result is BatchTranslateResult.Success)
            val firstReq = server.takeRequest()
            val secondReq = server.takeRequest()
            assertTrue(firstReq.path.orEmpty().contains("gemini-2.5-flash-lite"))
            assertTrue(secondReq.path.orEmpty().contains("gemini-flash-lite-latest:"))
        }
    }

    @Test
    fun fallsBackAcrossOrderedListAndDiscoversBestModelOnceOnAll404() = runBlocking {
        MockWebServer().use { server ->
            val modelsJson = """
                {
                  "models": [
                    {"name": "models/text-embedding-004", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-2.5-flash-preview-tts", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-3.0-flash", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-3.0-flash-lite", "supportedGenerationMethods": ["generateContent"]}
                  ]
                }
            """.trimIndent()
            // Batch 1: primary + 2 fallbacks 404 -> discovery -> retry succeeds with gemini-3.0-flash-lite
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200).setBody(modelsJson))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"[{\"i\":0,\"t\":\"Halo\"}]"}]}}]}""",
                ),
            )
            // Batch 2: uses cached discovered model directly without calling /v1beta/models again
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"[{\"i\":0,\"t\":\"Dunia\"}]"}]}}]}""",
                ),
            )

            val fakeKey = "TEST_KEY_PLACEHOLDER_0123456789"
            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { fakeKey },
                baseUrl = server.url("/").toString(),
            )
            val first = translator.translateBatch("en", listOf(0 to "Hello"))
            assertTrue(first is BatchTranslateResult.Success)
            assertEquals("Halo", (first as BatchTranslateResult.Success).translations[0])

            val second = translator.translateBatch("en", listOf(0 to "World"))
            assertTrue(second is BatchTranslateResult.Success)
            assertEquals("Dunia", (second as BatchTranslateResult.Success).translations[0])

            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            val req3 = server.takeRequest()
            val discoverReq = server.takeRequest()
            val retryReq = server.takeRequest()
            val cachedReq = server.takeRequest()

            assertTrue(req1.path.orEmpty().contains("gemini-2.5-flash-lite:"))
            assertTrue(req2.path.orEmpty().contains("gemini-flash-lite-latest:"))
            assertTrue(req3.path.orEmpty().contains("gemini-flash-latest:"))
            assertEquals("/v1beta/models", discoverReq.path)
            assertEquals(fakeKey, discoverReq.getHeader("x-goog-api-key"))
            assertFalse(discoverReq.path.orEmpty().contains("key="))
            assertTrue(retryReq.path.orEmpty().contains("gemini-3.0-flash-lite:"))
            assertTrue(cachedReq.path.orEmpty().contains("gemini-3.0-flash-lite:"))
        }
    }

    @Test
    fun discoveryFailureReturnsTransientErrorAndIsNotRepeated() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))

            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { "TEST_KEY_PLACEHOLDER_0123456789" },
                baseUrl = server.url("/").toString(),
            )
            assertTrue(translator.translateBatch("en", listOf(0 to "One")) is BatchTranslateResult.TransientError)
            assertTrue(translator.translateBatch("en", listOf(0 to "Two")) is BatchTranslateResult.TransientError)
            assertEquals(7, server.requestCount)
        }
    }

    @Test
    fun classifies429AsRateLimitedWithRetryAfterAnd401AsInvalidKey() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "45"))
            server.enqueue(MockResponse().setResponseCode(401))

            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { "TEST_KEY_PLACEHOLDER_0123456789" },
                baseUrl = server.url("/").toString(),
            )
            val rateLimited = translator.translateBatch("en", listOf(0 to "Hello"))
            assertTrue(rateLimited is BatchTranslateResult.RateLimited)
            assertEquals(45_000L, (rateLimited as BatchTranslateResult.RateLimited).retryAfterMs)

            val invalid = translator.translateBatch("en", listOf(0 to "Hello"))
            assertTrue(invalid is BatchTranslateResult.InvalidApiKey)
        }
    }

    @Test
    fun rejectsMalformedOrIncompleteJsonForSafeFallback() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"[{\"i\":0,\"t\":\"Hanya satu\"}]"}]}}]}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"not-json-at-all"}]}}]}""",
                ),
            )

            val translator = GeminiSubtitleTranslator(
                apiKeyProvider = { "TEST_KEY_PLACEHOLDER_0123456789" },
                baseUrl = server.url("/").toString(),
            )
            val incomplete = translator.translateBatch("en", listOf(0 to "One", 1 to "Two"))
            assertTrue(incomplete is BatchTranslateResult.TransientError)

            val malformed = translator.translateBatch("en", listOf(0 to "One"))
            assertTrue(malformed is BatchTranslateResult.TransientError)
        }
    }
}
