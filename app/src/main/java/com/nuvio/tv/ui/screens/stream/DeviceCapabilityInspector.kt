package com.nuvio.tv.ui.screens.stream

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.ui.screens.settings.MemoryBudget

@UnstableApi
internal object DeviceCapabilityInspector {
    @Volatile
    private var cachedBaseProfile: DeviceCapabilityProfile? = null

    fun inspect(
        context: Context,
        dvConversionEnabled: Boolean,
    ): DeviceCapabilityProfile {
        val base = cachedBaseProfile ?: synchronized(this) {
            cachedBaseProfile ?: inspectHardware(context).also { cachedBaseProfile = it }
        }
        return base.copy(dvConversionEnabled = dvConversionEnabled)
    }

    private fun inspectHardware(context: Context): DeviceCapabilityProfile {
        val display = resolvePrimaryDisplay(context)
        val displayHeight = resolveDisplayHeight(context, display)
        var supportsHdr10 = false
        var supportsDv = false
        if (display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val hdrTypes = runCatching {
                @Suppress("DEPRECATION")
                display.hdrCapabilities?.supportedHdrTypes
            }.getOrNull()
            if (hdrTypes != null) {
                supportsHdr10 = hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_HDR10)
                supportsDv = hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
            }
        }

        var hasHwAv1 = false
        var hasHwHevc10 = false
        var hasHwH264 = false
        var maxHwHeight = 1080
        var maxBitrateBps = 0

        runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in codecList.codecInfos) {
                if (info.isEncoder) continue
                if (!isHardwareDecoder(info)) continue
                for (type in info.supportedTypes) {
                    val mime = type.lowercase()
                    val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                    val videoCaps = caps.videoCapabilities ?: continue
                    val supportedUpperHeight = videoCaps.supportedHeights?.upper ?: 0
                    if (supportedUpperHeight > maxHwHeight) {
                        maxHwHeight = supportedUpperHeight
                    }
                    val upperBitrate = videoCaps.bitrateRange?.upper ?: 0
                    if (upperBitrate > maxBitrateBps) {
                        maxBitrateBps = upperBitrate
                    }
                    when (mime) {
                        "video/av01" -> hasHwAv1 = true
                        "video/avc" -> hasHwH264 = true
                        "video/hevc" -> {
                            val hasMain10 = caps.profileLevels.any {
                                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                        it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                            }
                            if (hasMain10) hasHwHevc10 = true
                        }
                    }
                }
            }
        }

        val maxHwBitrateMbps = if (maxBitrateBps > 0) {
            maxBitrateBps / 1_000_000.0
        } else {
            null
        }

        return DeviceCapabilityProfile(
            maxDisplayHeight = displayHeight,
            supportsHdr10 = supportsHdr10,
            supportsDolbyVision = supportsDv,
            hasHwAv1 = hasHwAv1,
            hasHwHevc10Bit = hasHwHevc10,
            hasHwH264 = hasHwH264,
            maxHwVideoHeight = maxHwHeight.coerceAtLeast(480),
            maxHwBitrateMbps = maxHwBitrateMbps,
            isLowRamTier = MemoryBudget.isLowRamTier,
            dvConversionEnabled = false,
        )
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") &&
            !name.startsWith("c2.android.") &&
            !name.contains(".sw.")
    }

    private fun resolvePrimaryDisplay(context: Context): Display? =
        runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()

    private fun resolveDisplayHeight(context: Context, display: Display?): Int {
        if (display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val modeHeight = runCatching {
                maxOf(display.mode.physicalHeight, display.mode.physicalWidth.let { if (display.mode.physicalHeight == 0) 0 else minOf(it, display.mode.physicalHeight) })
            }.getOrNull()
            if (modeHeight != null && modeHeight > 0) return modeHeight
        }
        return runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.getRealMetrics(metrics)
            minOf(metrics.widthPixels, metrics.heightPixels).takeIf { it > 0 } ?: 1080
        }.getOrDefault(1080)
    }
}
