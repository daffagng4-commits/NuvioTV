package com.nuvio.tv.ui.screens.stream

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal sealed interface PreFlightProbeResult {
    data class Selected(
        val candidate: EasyModeRankedCandidate,
        val probesExecuted: Int,
        val probedBitrateMbps: Double? = null,
        val usedFallbackCandidate: Boolean = false,
    ) : PreFlightProbeResult

    data class NoHealthyCandidate(
        val probesExecuted: Int,
        val lastRejectionReason: String? = null,
    ) : PreFlightProbeResult
}

/**
 * Sequential lightweight HTTP Range prober that validates Easy Mode candidates
 * one by one and stops immediately at the first healthy stream.
 */
internal class StreamPreFlightProber(
    baseClient: OkHttpClient,
    private val blacklist: SessionBadStreamBlacklistStore = SessionBadStreamBlacklist.store,
    private val maxProbes: Int = DEFAULT_MAX_PROBES,
    private val minNonHlsBytes: Long = MIN_NON_HLS_BYTES,
    probeTimeoutMs: Long = PROBE_TIMEOUT_MS,
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(probeTimeoutMs.coerceAtLeast(500L), TimeUnit.MILLISECONDS)
        .readTimeout(probeTimeoutMs.coerceAtLeast(500L), TimeUnit.MILLISECONDS)
        .callTimeout((probeTimeoutMs + 500L).coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class DeferredFallback(
        val candidate: EasyModeRankedCandidate,
        val probedBitrateMbps: Double,
    )

    suspend fun selectFirstHealthy(
        candidates: List<EasyModeRankedCandidate>,
        device: DeviceCapabilityProfile,
        fallbackRuntimeMinutes: Int? = null,
        contentType: String? = null,
        softCapMbps: Double = EASY_MODE_SOFT_CAP_MBPS,
    ): PreFlightProbeResult = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) {
            return@withContext PreFlightProbeResult.NoHealthyCandidate(
                probesExecuted = 0,
                lastRejectionReason = "no_candidates",
            )
        }

        var probesExecuted = 0
        var lastRejectionReason: String? = null
        var deferredFallback: DeferredFallback? = null
        var firstSoftTimeoutCandidate: EasyModeRankedCandidate? = null

        for (i in candidates.indices) {
            val candidate = candidates[i]
            if (blacklist.isBlacklisted(candidate.stream)) continue

            val directUrl = candidate.stream.getStreamUrl()?.takeIf { it.isNotBlank() }
            if (candidate.streamClass == EasyModeClass.CLASS_D_P2P_TORRENT ||
                candidate.stream.serverTarget != null ||
                directUrl == null
            ) {
                val fallback = deferredFallback
                if (fallback != null && candidate.streamClass == EasyModeClass.CLASS_D_P2P_TORRENT) {
                    return@withContext PreFlightProbeResult.Selected(
                        candidate = fallback.candidate,
                        probesExecuted = probesExecuted,
                        probedBitrateMbps = fallback.probedBitrateMbps,
                        usedFallbackCandidate = true,
                    )
                }
                val softFallback = firstSoftTimeoutCandidate
                if (softFallback != null && candidate.streamClass == EasyModeClass.CLASS_D_P2P_TORRENT) {
                    return@withContext PreFlightProbeResult.Selected(
                        candidate = softFallback,
                        probesExecuted = probesExecuted,
                        probedBitrateMbps = softFallback.effectiveBitrateMbps,
                        usedFallbackCandidate = true,
                    )
                }
                return@withContext PreFlightProbeResult.Selected(
                    candidate = candidate,
                    probesExecuted = probesExecuted,
                )
            }

            val existingFallback = deferredFallback
            if (existingFallback != null && candidate.streamClass == EasyModeClass.CLASS_C_HIGH_BITRATE_FALLBACK) {
                val nextBitrate = candidate.effectiveBitrateMbps ?: Double.MAX_VALUE
                if (existingFallback.probedBitrateMbps <= nextBitrate || probesExecuted >= maxProbes) {
                    return@withContext PreFlightProbeResult.Selected(
                        candidate = existingFallback.candidate,
                        probesExecuted = probesExecuted,
                        probedBitrateMbps = existingFallback.probedBitrateMbps,
                        usedFallbackCandidate = true,
                    )
                }
            }

            if (probesExecuted >= maxProbes) {
                break
            }

            probesExecuted += 1
            val outcome = probeSingle(
                candidate = candidate,
                url = directUrl,
                device = device,
                fallbackRuntimeMinutes = fallbackRuntimeMinutes,
                contentType = contentType,
                softCapMbps = softCapMbps,
            )

            when (outcome) {
                is SingleProbeOutcome.Healthy -> {
                    return@withContext PreFlightProbeResult.Selected(
                        candidate = candidate,
                        probesExecuted = probesExecuted,
                        probedBitrateMbps = outcome.probedBitrateMbps,
                    )
                }
                is SingleProbeOutcome.OverSoftCapFallback -> {
                    val currentBest = deferredFallback
                    if (currentBest == null || outcome.probedBitrateMbps < currentBest.probedBitrateMbps) {
                        deferredFallback = DeferredFallback(candidate, outcome.probedBitrateMbps)
                    }
                    lastRejectionReason = "over_soft_cap"
                    val hasMoreClassAB = candidates.drop(i + 1).any {
                        !blacklist.isBlacklisted(it.stream) &&
                            (it.streamClass == EasyModeClass.CLASS_A_SAFE_HTTP ||
                                it.streamClass == EasyModeClass.CLASS_B_UNKNOWN_HTTP)
                    }
                    if (!hasMoreClassAB || probesExecuted >= maxProbes) {
                        val best = deferredFallback
                        return@withContext PreFlightProbeResult.Selected(
                            candidate = best.candidate,
                            probesExecuted = probesExecuted,
                            probedBitrateMbps = best.probedBitrateMbps,
                            usedFallbackCandidate = true,
                        )
                    }
                }
                is SingleProbeOutcome.SoftTimeout -> {
                    // Never blacklist transient timeouts; fall back to the first timed-out
                    // candidate if no faster healthy source responds.
                    if (firstSoftTimeoutCandidate == null) {
                        firstSoftTimeoutCandidate = candidate
                    }
                    lastRejectionReason = outcome.reason
                }
                is SingleProbeOutcome.HwIncompatible -> {
                    lastRejectionReason = outcome.reason
                }
                is SingleProbeOutcome.Rejected -> {
                    blacklist.markBad(candidate.stream, outcome.reason)
                    lastRejectionReason = outcome.reason
                }
            }
        }

        val fallback = deferredFallback
        val softFallback = firstSoftTimeoutCandidate
        when {
            fallback != null -> PreFlightProbeResult.Selected(
                candidate = fallback.candidate,
                probesExecuted = probesExecuted,
                probedBitrateMbps = fallback.probedBitrateMbps,
                usedFallbackCandidate = true,
            )
            softFallback != null -> PreFlightProbeResult.Selected(
                candidate = softFallback,
                probesExecuted = probesExecuted,
                probedBitrateMbps = softFallback.effectiveBitrateMbps,
                usedFallbackCandidate = true,
            )
            else -> PreFlightProbeResult.NoHealthyCandidate(
                probesExecuted = probesExecuted,
                lastRejectionReason = lastRejectionReason,
            )
        }
    }

    private sealed interface SingleProbeOutcome {
        data class Healthy(val probedBitrateMbps: Double?) : SingleProbeOutcome
        data class OverSoftCapFallback(val probedBitrateMbps: Double) : SingleProbeOutcome
        data class SoftTimeout(val reason: String) : SingleProbeOutcome
        data class HwIncompatible(val reason: String) : SingleProbeOutcome
        data class Rejected(val reason: String) : SingleProbeOutcome
    }

    private fun probeSingle(
        candidate: EasyModeRankedCandidate,
        url: String,
        device: DeviceCapabilityProfile,
        fallbackRuntimeMinutes: Int?,
        contentType: String?,
        softCapMbps: Double,
    ): SingleProbeOutcome {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()

        candidate.stream.behaviorHints?.proxyHeaders?.request?.forEach { (rawKey, rawValue) ->
            val key = rawKey.trim()
            if (key.isEmpty()) return@forEach
            if (key.equals("Range", ignoreCase = true)) return@forEach
            if (key.equals("Accept-Encoding", ignoreCase = true)) return@forEach
            if (key.equals("Host", ignoreCase = true)) return@forEach
            val value = rawValue.replace("\r", "").replace("\n", "")
            runCatching { requestBuilder.header(key, value) }
        }
        requestBuilder.header("Range", "bytes=0-${PREFIX_READ_BYTES - 1}")
        requestBuilder.header("Accept-Encoding", "identity")

        val call = client.newCall(requestBuilder.build())
        var response: Response? = null
        return try {
            response = call.execute()
            val code = response.code
            if (code != 200 && code != 206) {
                return SingleProbeOutcome.Rejected("http_$code")
            }

            val contentTypeHeader = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
            val mediaType = contentTypeHeader.substringBefore(';').trim()
            if (mediaType == "text/html" ||
                mediaType == "application/json" ||
                mediaType == "application/problem+json"
            ) {
                return SingleProbeOutcome.Rejected("content_type_$mediaType")
            }

            val prefixBytes = readUpToBytes(response, PREFIX_READ_BYTES)
            // Immediately cancel call so a server ignoring Range (200 OK) does not stream gigabytes.
            call.cancel()

            val prefixText = String(prefixBytes, Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trimStart()
            val finalUrl = response.request.url.toString()
            val isHls = candidate.isHls ||
                EasyModeStreamRanker.isHlsUrl(finalUrl) ||
                contentTypeHeader.contains("mpegurl")

            if (isHls) {
                return if (prefixText.startsWith("#EXTM3U")) {
                    SingleProbeOutcome.Healthy(probedBitrateMbps = null)
                } else {
                    SingleProbeOutcome.Rejected("invalid_hls_manifest")
                }
            }

            val lowerPrefix = prefixText.lowercase(Locale.US)
            if (lowerPrefix.startsWith("<!doctype html") || lowerPrefix.startsWith("<html")) {
                return SingleProbeOutcome.Rejected("html_error_body")
            }

            val totalBytes = parseTotalBytes(response, code)
            val normalizedContentType = contentType?.trim()?.lowercase(Locale.US)
            val enforceSmallFileCheck = (fallbackRuntimeMinutes ?: 0) >= MIN_DURATION_FOR_SMALL_FILE_REJECT_MINUTES ||
                (fallbackRuntimeMinutes == null && normalizedContentType in FEATURE_CONTENT_TYPES)
            if (totalBytes != null &&
                totalBytes < minNonHlsBytes &&
                enforceSmallFileCheck
            ) {
                return SingleProbeOutcome.Rejected("placeholder_small_file_$totalBytes")
            }

            if (candidate.streamClass == EasyModeClass.CLASS_B_UNKNOWN_HTTP &&
                totalBytes != null &&
                fallbackRuntimeMinutes != null &&
                fallbackRuntimeMinutes > 0
            ) {
                val probedMbps = (totalBytes.toDouble() * 8.0) / (fallbackRuntimeMinutes * 60.0 * 1_000_000.0)
                if (device.maxHwBitrateMbps != null && probedMbps > device.maxHwBitrateMbps) {
                    return SingleProbeOutcome.HwIncompatible("hw_bitrate_exceeded")
                }
                if (probedMbps > softCapMbps) {
                    return SingleProbeOutcome.OverSoftCapFallback(probedMbps)
                }
                return SingleProbeOutcome.Healthy(probedBitrateMbps = probedMbps)
            }

            SingleProbeOutcome.Healthy(probedBitrateMbps = candidate.effectiveBitrateMbps)
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: SocketTimeoutException) {
            SingleProbeOutcome.SoftTimeout("soft_timeout_${e.javaClass.simpleName}")
        } catch (e: InterruptedIOException) {
            SingleProbeOutcome.SoftTimeout("soft_timeout_${e.javaClass.simpleName}")
        } catch (e: IOException) {
            val isTimeout = e.cause is SocketTimeoutException ||
                e.cause is InterruptedIOException ||
                e.message?.contains("timeout", ignoreCase = true) == true
            if (isTimeout) {
                SingleProbeOutcome.SoftTimeout("soft_timeout_${e.javaClass.simpleName}")
            } else {
                SingleProbeOutcome.Rejected("io_${e.javaClass.simpleName}")
            }
        } catch (e: Exception) {
            SingleProbeOutcome.Rejected("err_${e.javaClass.simpleName}")
        } finally {
            runCatching { response?.close() }
        }
    }

    private fun readUpToBytes(response: Response, maxBytes: Int): ByteArray {
        val body = response.body
        val input = body.byteStream()
        val out = ByteArray(maxBytes)
        var total = 0
        var read = 0
        while (total < maxBytes && input.read(out, total, maxBytes - total).also { read = it } != -1) {
            total += read
        }
        return if (total == out.size) out else out.copyOf(total)
    }

    private fun parseTotalBytes(response: Response, code: Int): Long? {
        val contentRange = response.header("Content-Range")
        if (!contentRange.isNullOrBlank()) {
            CONTENT_RANGE_TOTAL_REGEX.find(contentRange)?.groupValues?.getOrNull(1)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?.let { return it }
        }
        // Only trust Content-Length on 200 OK; on 206 Partial Content it is merely the slice length.
        if (code == 200) {
            return response.header("Content-Length")
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        }
        return null
    }

    companion object {
        const val DEFAULT_MAX_PROBES = 4
        const val MIN_NON_HLS_BYTES = 15L * 1024L * 1024L
        const val MIN_DURATION_FOR_SMALL_FILE_REJECT_MINUTES = 20
        const val PROBE_TIMEOUT_MS = 4_000L
        const val PREFIX_READ_BYTES = 1024

        private val FEATURE_CONTENT_TYPES = setOf("movie", "series", "tv")
        private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)
    }
}
