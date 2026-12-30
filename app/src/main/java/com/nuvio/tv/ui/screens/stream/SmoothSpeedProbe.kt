package com.nuvio.tv.ui.screens.stream

import android.content.Context
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.network.FastComSpeedTester

@UnstableApi
internal object SmoothSpeedProbe {
    suspend fun measureOrCached(
        context: Context,
        candidateUrl: String? = null,
        forceRefresh: Boolean = false,
    ): Double? = FastComSpeedTester.measureQuickOrCachedMbps(
        context = context,
        fallbackUrl = candidateUrl,
        forceRefresh = forceRefresh,
    )
}
