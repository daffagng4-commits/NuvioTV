package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamAutoPlayPolicyTest {

    @Test
    fun easyModeEnablesAutoPlayWithoutMutatingOriginalMode() {
        val oriManual = PlayerSettings(
            easyModeEnabled = false,
            streamReuseLastLinkEnabled = false,
            streamAutoPlayReuseBingeGroup = false,
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
        )
        assertFalse(StreamAutoPlayPolicy.isEffectivelyEnabled(oriManual))

        val easyMode = oriManual.copy(easyModeEnabled = true)
        assertTrue(StreamAutoPlayPolicy.isEffectivelyEnabled(easyMode))
        assertEquals(StreamAutoPlayMode.MANUAL, easyMode.streamAutoPlayMode)
    }
}
