package com.nuvio.tv.core.iptv

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XtreamRepositoryTest {
    private lateinit var server: MockWebServer
    private var currentCredentials: XtreamCredentials? = null
    private lateinit var repository: XtreamRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        currentCredentials = XtreamCredentials(
            serverUrl = server.url("/").toString().trimEnd('/'),
            username = "testuser",
            password = "testpassword",
        )
        repository = XtreamRepository(
            okHttpClient = OkHttpClient(),
            credentialsProvider = { currentCredentials },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun verifyAccountParsesSuccessAndAuthFailure() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "user_info": {
                    "auth": 1,
                    "status": "Active",
                    "exp_date": "1893456000",
                    "active_cons": "1",
                    "max_connections": "3",
                    "is_trial": "0",
                    "allowed_output_formats": ["m3u8", "ts"]
                  }
                }
                """.trimIndent(),
            ),
        )
        val ok = repository.verifyAccount(currentCredentials!!)
        assertTrue(ok is XtreamVerifyResult.Success)
        val info = (ok as XtreamVerifyResult.Success).accountInfo
        assertTrue(info.isActive)
        assertEquals(1, info.activeCons)
        assertEquals(3, info.maxConnections)
        assertEquals(listOf("m3u8", "ts"), info.allowedOutputFormats)

        server.enqueue(MockResponse().setBody("""{"user_info":{"auth":0,"message":"Invalid login"}}"""))
        val bad = repository.verifyAccount(currentCredentials!!)
        assertTrue(bad is XtreamVerifyResult.Failure)
        assertEquals(401, (bad as XtreamVerifyResult.Failure).httpCode)
    }

    @Test
    fun lazyLoadChannelsEnforcesMaxThreeCategoryLruCache() = runBlocking {
        fun channelBody(id: Int, name: String, catId: String) =
            """[{"stream_id":$id,"name":"$name","category_id":"$catId","stream_icon":"http://img/$id.png"}]"""

        server.enqueue(MockResponse().setBody(channelBody(1, "Cat1 Ch", "1")))
        server.enqueue(MockResponse().setBody(channelBody(2, "Cat2 Ch", "2")))
        server.enqueue(MockResponse().setBody(channelBody(3, "Cat3 Ch", "3")))
        server.enqueue(MockResponse().setBody(channelBody(4, "Cat4 Ch", "4")))

        assertTrue(repository.getLiveChannelsByCategory("1").isSuccess)
        assertTrue(repository.getLiveChannelsByCategory("2").isSuccess)
        assertTrue(repository.getLiveChannelsByCategory("3").isSuccess)
        assertEquals(3, server.requestCount)

        // Touch category 1 so it becomes MRU; category 2 becomes LRU.
        assertTrue(repository.getLiveChannelsByCategory("1").isSuccess)
        assertEquals(3, server.requestCount)

        // Loading category 4 must evict category 2 (the LRU entry), keeping size at 3.
        assertTrue(repository.getLiveChannelsByCategory("4").isSuccess)
        assertEquals(4, server.requestCount)
        val cached = repository.cachedCategoryIdsSnapshot()
        assertEquals(3, cached.size)
        assertFalse(cached.contains("2"))
        assertTrue(cached.containsAll(listOf("1", "3", "4")))
    }

    @Test
    fun unconfiguredAccountMakesZeroNetworkCalls() = runBlocking {
        currentCredentials = null
        val cats = repository.getLiveCategories()
        val ch = repository.getLiveChannelsByCategory("1")
        assertTrue(cats.isFailure)
        assertTrue(ch.isFailure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun filterChannelsInMemoryMatchesCaseInsensitively() {
        val list = listOf(
            XtreamLiveChannel(1, "RCTI HD", "1"),
            XtreamLiveChannel(2, "SCTV HD", "1"),
            XtreamLiveChannel(3, "beIN Sports 1", "1"),
        )
        assertEquals(3, XtreamRepository.filterChannelsInMemory(list, "").size)
        assertEquals(1, XtreamRepository.filterChannelsInMemory(list, "bein").size)
    }
}
