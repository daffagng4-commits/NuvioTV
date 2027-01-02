package com.nuvio.tv.updater

import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request

private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
private const val DEFAULT_PROGRESS_INTERVAL_MS = 150L
private const val PROGRESS_BYTE_JUMP_THRESHOLD = 1024L * 1024L

@Singleton
class ApkDownloader @Inject constructor(
    private val okHttpClient: OkHttpClient
) {

    suspend fun download(
        url: String,
        destinationFile: File,
        fallbackTotalBytes: Long? = null,
        minProgressIntervalMs: Long = DEFAULT_PROGRESS_INTERVAL_MS,
        clockMs: () -> Long = SystemClock::elapsedRealtime,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): Result<File> {
        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists()) destinationFile.delete()

        val request = Request.Builder()
            .url(url)
            .build()
        val call = okHttpClient.newCall(request)

        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    error("Download failed: HTTP ${response.code}")
                }

                val body = response.body
                val total = body.contentLength().takeIf { it > 0L }
                    ?: fallbackTotalBytes?.takeIf { it > 0L }

                onProgress(0L, total)
                var lastEmitMs = clockMs()
                var lastEmitBytes = 0L

                body.byteStream().use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                        var downloaded = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = clockMs()
                            val elapsed = now - lastEmitMs
                            val jumped = downloaded - lastEmitBytes
                            if (elapsed >= minProgressIntervalMs || jumped >= PROGRESS_BYTE_JUMP_THRESHOLD) {
                                onProgress(downloaded, total)
                                lastEmitMs = now
                                lastEmitBytes = downloaded
                            }
                        }
                        if (downloaded != lastEmitBytes) {
                            onProgress(downloaded, total)
                        }
                        output.flush()
                    }
                }
            }
            Result.success(destinationFile)
        } catch (e: CancellationException) {
            call.cancel()
            destinationFile.delete()
            throw e
        } catch (e: Throwable) {
            destinationFile.delete()
            Result.failure(e)
        }
    }
}
