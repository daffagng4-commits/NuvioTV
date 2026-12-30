package com.nuvio.tv.core.storage

import android.content.Context
import coil3.SingletonImageLoader
import java.io.File
import java.util.Locale

data class CacheStats(
    val totalBytes: Long,
    val byDirectoryBytes: Map<String, Long>,
    val formattedSize: String,
)

data class CacheClearResult(
    val clearedBytes: Long,
    val remainingBytes: Long,
)

/**
 * Safely measures and clears ONLY temporary disk cache directories.
 * Never touches DataStore, SharedPreferences, databases, or ML Kit offline models.
 */
object AppCacheCleaner {
    val SAFE_CACHE_DIR_NAMES: List<String> = listOf(
        "image_cache",
        "coil3_disk_cache",
        "badge_cache",
        "subtitles",
        "sub_translations",
        "http_cache_v2",
        "addon_http_cache",
    )

    fun measureCache(cacheRootDir: File): CacheStats {
        val byDir = LinkedHashMap<String, Long>()
        var total = 0L
        for (dirName in SAFE_CACHE_DIR_NAMES) {
            val target = File(cacheRootDir, dirName)
            val bytes = directorySizeBytes(target)
            byDir[dirName] = bytes
            total += bytes
        }
        return CacheStats(
            totalBytes = total,
            byDirectoryBytes = byDir,
            formattedSize = formatMegabytes(total),
        )
    }

    fun clearSafeCaches(cacheRootDir: File): CacheClearResult {
        val before = measureCache(cacheRootDir).totalBytes
        for (dirName in SAFE_CACHE_DIR_NAMES) {
            val target = File(cacheRootDir, dirName)
            if (target.exists()) {
                deleteChildrenRecursively(target)
            }
        }
        val after = measureCache(cacheRootDir).totalBytes
        return CacheClearResult(
            clearedBytes = (before - after).coerceAtLeast(0L),
            remainingBytes = after,
        )
    }

    fun clearSafeCaches(context: Context): CacheClearResult {
        val diskResult = clearSafeCaches(context.cacheDir)
        runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
        return diskResult
    }

    fun formatMegabytes(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        val mb = safeBytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }

    private fun directorySizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length().coerceAtLeast(0L)
        val children = file.listFiles() ?: return 0L
        var sum = 0L
        for (child in children) {
            sum += directorySizeBytes(child)
        }
        return sum
    }

    private fun deleteChildrenRecursively(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                child.deleteRecursively()
            } else {
                child.delete()
            }
        }
    }
}
