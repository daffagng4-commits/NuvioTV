package com.nuvio.tv.core.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppCacheCleanerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun measuresAndClearsOnlySafeCacheDirsAndPreservesProtectedData() {
        val cacheRoot = tempFolder.newFolder("cache")
        val imageCache = File(cacheRoot, "image_cache").apply { mkdirs() }
        val subtitles = File(cacheRoot, "subtitles").apply { mkdirs() }
        val subTranslations = File(cacheRoot, "sub_translations").apply { mkdirs() }
        val httpCache = File(cacheRoot, "http_cache_v2").apply { mkdirs() }
        val addonHttpCache = File(cacheRoot, "addon_http_cache").apply { mkdirs() }

        File(imageCache, "poster.bin").writeBytes(ByteArray(1024))
        File(subtitles, "ep1.srt").writeBytes(ByteArray(512))
        File(subTranslations, "ep1.json").writeBytes(ByteArray(256))
        File(httpCache, "entry").writeBytes(ByteArray(2048))
        File(addonHttpCache, "resp").writeBytes(ByteArray(1024))

        // Protected directories outside allowlist (simulating DataStore / prefs / ML Kit)
        val datastoreDir = File(cacheRoot, "datastore").apply { mkdirs() }
        val datastoreFile = File(datastoreDir, "player_settings.preferences_pb").apply {
            writeText("KEEP_DATASTORE")
        }
        val sharedPrefsDir = File(cacheRoot, "shared_prefs").apply { mkdirs() }
        val prefsFile = File(sharedPrefsDir, "subtitle_translate_settings.xml").apply {
            writeText("KEEP_PREFS")
        }
        val mlkitDir = File(cacheRoot, "mlkit_models").apply { mkdirs() }
        val mlkitFile = File(mlkitDir, "en_id.model").apply {
            writeText("KEEP_MLKIT")
        }
        val noBackupDir = File(cacheRoot, "no_backup").apply { mkdirs() }
        val noBackupFile = File(noBackupDir, "model.bin").apply {
            writeText("KEEP_NOBACKUP")
        }

        val expectedSafeBytes = (1024 + 512 + 256 + 2048 + 1024).toLong()
        val statsBefore = AppCacheCleaner.measureCache(cacheRoot)
        assertEquals(expectedSafeBytes, statsBefore.totalBytes)

        val result = AppCacheCleaner.clearSafeCaches(cacheRoot)
        assertEquals(expectedSafeBytes, result.clearedBytes)
        assertEquals(0L, result.remainingBytes)
        assertEquals(0L, AppCacheCleaner.measureCache(cacheRoot).totalBytes)

        assertTrue(datastoreFile.exists())
        assertEquals("KEEP_DATASTORE", datastoreFile.readText())
        assertTrue(prefsFile.exists())
        assertEquals("KEEP_PREFS", prefsFile.readText())
        assertTrue(mlkitFile.exists())
        assertEquals("KEEP_MLKIT", mlkitFile.readText())
        assertTrue(noBackupFile.exists())
        assertEquals("KEEP_NOBACKUP", noBackupFile.readText())
    }

    @Test
    fun formatsMegabytesDeterministically() {
        assertEquals("0.0 MB", AppCacheCleaner.formatMegabytes(0L))
        assertEquals("0.0 MB", AppCacheCleaner.formatMegabytes(-100L))
        assertEquals("1.0 MB", AppCacheCleaner.formatMegabytes(1024L * 1024L))
        assertEquals("12.5 MB", AppCacheCleaner.formatMegabytes((12.5 * 1024 * 1024).toLong()))
    }
}
