package com.nuvio.tv.updater

import android.content.Context
import com.nuvio.tv.updater.model.AppUpdate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkDownloaderAndStoreProgressTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var downloader: ApkDownloader

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        downloader = ApkDownloader(client)
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun `throttles intermediate emissions and always emits initial zero and final total`() = runTest {
        val payloadSize = 512 * 1024 // 512 KB (8 chunks of 64 KB)
        val payload = ByteArray(payloadSize) { (it % 127).toByte() }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload)),
        )

        val clock = AtomicLong(1_000L)
        val emissions = mutableListOf<Pair<Long, Long?>>()
        val dest = File(tempFolder.root, "throttled.apk")

        val result = downloader.download(
            url = server.url("/nuvio.apk").toString(),
            destinationFile = dest,
            minProgressIntervalMs = 150L,
            clockMs = { clock.get() },
            onProgress = { downloaded, total ->
                emissions.add(downloaded to total)
            },
        )

        assertTrue(result.isSuccess)
        assertEquals(payloadSize.toLong(), dest.length())
        assertEquals(0L to payloadSize.toLong(), emissions.first())
        assertEquals(payloadSize.toLong() to payloadSize.toLong(), emissions.last())
        // With a frozen clock and payload < 1 MB, only initial (0) and final (512 KB) should emit.
        assertEquals(2, emissions.size)
    }

    @Test
    fun `emits intermediate update on 1MB byte jump even when clock is frozen`() = runTest {
        val payloadSize = 1_536 * 1024 // 1.5 MB
        val payload = ByteArray(payloadSize) { (it % 97).toByte() }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload)),
        )

        val emissions = mutableListOf<Pair<Long, Long?>>()
        val dest = File(tempFolder.root, "byte-jump.apk")

        val result = downloader.download(
            url = server.url("/large.apk").toString(),
            destinationFile = dest,
            minProgressIntervalMs = 60_000L,
            clockMs = { 500L },
            onProgress = { downloaded, total ->
                emissions.add(downloaded to total)
            },
        )

        assertTrue(result.isSuccess)
        assertEquals(0L to payloadSize.toLong(), emissions.first())
        assertEquals(payloadSize.toLong() to payloadSize.toLong(), emissions.last())
        assertTrue(
            "Expected at least 3 emissions (0, >=1MB jump, final), got $emissions",
            emissions.size >= 3,
        )
        assertTrue(
            emissions.drop(1).dropLast(1).any { (bytes, _) -> bytes >= 1024L * 1024L },
        )
    }

    @Test
    fun `falls back to fallbackTotalBytes when content length is omitted`() = runTest {
        val payload = ByteArray(192 * 1024) { 0x2A }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setChunkedBody(Buffer().write(payload), 32 * 1024),
        )

        val emissions = mutableListOf<Pair<Long, Long?>>()
        val dest = File(tempFolder.root, "chunked.apk")

        val result = downloader.download(
            url = server.url("/chunked.apk").toString(),
            destinationFile = dest,
            fallbackTotalBytes = payload.size.toLong(),
            minProgressIntervalMs = 0L,
            clockMs = { 100L },
            onProgress = { downloaded, total ->
                emissions.add(downloaded to total)
            },
        )

        assertTrue(result.isSuccess)
        assertTrue(emissions.isNotEmpty())
        assertTrue(emissions.all { (_, total) -> total == payload.size.toLong() })
        assertEquals(0L, emissions.first().first)
        assertEquals(payload.size.toLong(), emissions.last().first)
    }

    @Test
    fun `store streams activeDownload to second caller and reuses file without redownloading`() = runTest {
        val payloadSize = 1_536 * 1024 // 1.5 MB so 1 MB byte-jump emits mid-transfer even on frozen JVM clock
        val payload = ByteArray(payloadSize) { 0x55 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
                // Throttle so background caller holds downloadMutex while observer attaches.
                .throttleBody(512L * 1024L, 120L, TimeUnit.MILLISECONDS),
        )

        val storedTag = mutableListOf<Pair<String, String>?>()
        val preferences = mockk<UpdatePreferences>(relaxed = true)
        every { preferences.downloadedUpdate } answers { flowOf(storedTag.lastOrNull()) }
        coEvery { preferences.setDownloadedUpdate(any(), any()) } answers {
            val tag = firstArg<String?>()
            val path = secondArg<String?>()
            storedTag.add(if (tag != null && path != null) tag to path else null)
        }

        val filesDir = tempFolder.newFolder("files")
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir

        val store = UpdateDownloadStore(context, preferences, downloader)
        val update = AppUpdate(
            tag = "v1.2.99",
            title = "v1.2.99",
            notes = "",
            releaseUrl = null,
            assetName = "nuvio-tv-daffa.apk",
            assetUrl = server.url("/nuvio-tv-daffa.apk").toString(),
            assetSizeBytes = payloadSize.toLong(),
        )

        val observed = CopyOnWriteArrayList<UpdateDownloadProgress>()
        val collector = launch(Dispatchers.IO) {
            store.activeDownload.collect { snapshot ->
                if (snapshot != null) observed.add(snapshot)
            }
        }

        val firstCaller = async(Dispatchers.IO) { store.download(update) }
        withContext(Dispatchers.Default) {
            withTimeout(4_000L) {
                while (store.activeDownload.value == null) {
                    delay(15L)
                }
            }
        }
        val activeSnapshot = store.activeDownload.value
        assertNotNull(activeSnapshot)
        assertEquals("v1.2.99", activeSnapshot!!.tag)
        assertNotNull(activeSnapshot.fraction)

        val secondCaller = async(Dispatchers.IO) { store.download(update) }
        val firstResult = firstCaller.await()
        val secondResult = secondCaller.await()
        collector.cancelAndJoin()

        assertTrue(firstResult.isSuccess)
        assertTrue(secondResult.isSuccess)
        assertEquals(firstResult.getOrThrow().absolutePath, secondResult.getOrThrow().absolutePath)
        assertEquals(payloadSize.toLong(), firstResult.getOrThrow().length())
        assertEquals(1, server.requestCount)
        assertTrue(
            "Expected live mid-transfer activeDownload >= 1MB, got $observed",
            observed.any {
                it.tag == "v1.2.99" &&
                    it.downloadedBytes >= 1024L * 1024L &&
                    it.fraction != null &&
                    it.fraction!! > 0.5f
            },
        )
        assertNull(store.activeDownload.value)
    }

    @Test
    fun `store resets activeDownload to null on HTTP error and removes partial file`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val preferences = mockk<UpdatePreferences>(relaxed = true)
        every { preferences.downloadedUpdate } returns flowOf(null)
        val filesDir = tempFolder.newFolder("files-err")
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir

        val store = UpdateDownloadStore(context, preferences, downloader)
        val update = AppUpdate(
            tag = "v1.2.100",
            title = "v1.2.100",
            notes = "",
            releaseUrl = null,
            assetName = "err.apk",
            assetUrl = server.url("/err.apk").toString(),
            assetSizeBytes = 1024L,
        )

        val result = store.download(update)
        assertTrue(result.isFailure)
        assertNull(store.activeDownload.value)
        assertFalse(store.destinationFor(update).exists())
    }

    @Test
    fun `store resets activeDownload to null when download coroutine is cancelled`() = runTest {
        val payload = ByteArray(512 * 1024) { 0x11 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
                .throttleBody(8L * 1024L, 500L, TimeUnit.MILLISECONDS),
        )

        val preferences = mockk<UpdatePreferences>(relaxed = true)
        every { preferences.downloadedUpdate } returns flowOf(null)
        val filesDir = tempFolder.newFolder("files-cancel")
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir

        val store = UpdateDownloadStore(context, preferences, downloader)
        val update = AppUpdate(
            tag = "v1.2.101",
            title = "v1.2.101",
            notes = "",
            releaseUrl = null,
            assetName = "cancel.apk",
            assetUrl = server.url("/cancel.apk").toString(),
            assetSizeBytes = payload.size.toLong(),
        )

        val job = launch(Dispatchers.IO) {
            store.download(update)
        }
        withContext(Dispatchers.Default) {
            withTimeout(4_000L) {
                while (store.activeDownload.value == null) {
                    delay(15L)
                }
            }
        }
        job.cancelAndJoin()
        assertNull(store.activeDownload.value)
        assertFalse(store.destinationFor(update).exists())
    }
}
