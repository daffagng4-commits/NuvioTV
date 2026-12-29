package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import java.io.InputStream

internal object SileroVadBundle {
    const val ASSET_PATH = "silero_vad_v5_16k.bin"

    @Volatile
    private var cached: SileroVadWeights? = null
    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext ?: context
    }

    fun load(context: Context): SileroVadWeights {
        initialize(context)
        cached?.let { return it }
        return synchronized(lock) {
            cached ?: (context.applicationContext ?: context).assets.open(ASSET_PATH).use(::load).also { cached = it }
        }
    }

    fun load(): SileroVadWeights {
        cached?.let { return it }
        val context = checkNotNull(appContext) {
            "SileroVadBundle.initialize(context) must be called before load()"
        }
        return load(context)
    }

    fun load(stream: InputStream): SileroVadWeights =
        SileroVadWeights.read(stream.readBytes())
}
