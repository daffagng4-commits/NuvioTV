package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class IptvLiveRemoteKeyPolicyTest {

    @Test
    fun routesRemoteArrowsOkUpDownAndChannelKeysWhenAllOverlaysClosed() {
        fun resolve(keyCode: Int, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0, canZap: Boolean = true) =
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(
                isIptvLiveSession = true,
                canZap = canZap,
                controlsVisible = false,
                drawerVisible = false,
                anyOtherOverlayOpen = false,
                keyCode = keyCode,
                action = action,
                repeatCount = repeat,
            )

        assertEquals(IptvRemoteKeyAction.ZAP_PREVIOUS, resolve(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(IptvRemoteKeyAction.ZAP_NEXT, resolve(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(IptvRemoteKeyAction.OPEN_CHANNEL_DRAWER, resolve(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(IptvRemoteKeyAction.OPEN_CHANNEL_DRAWER, resolve(KeyEvent.KEYCODE_ENTER))
        assertEquals(IptvRemoteKeyAction.SHOW_CONTROL_BAR, resolve(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(IptvRemoteKeyAction.SHOW_CONTROL_BAR, resolve(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(IptvRemoteKeyAction.ZAP_NEXT, resolve(KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(IptvRemoteKeyAction.ZAP_PREVIOUS, resolve(KeyEvent.KEYCODE_CHANNEL_DOWN))

        // Repeat events guarded to protect max_connections=1 accounts
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_LEFT, repeat = 1))
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_RIGHT, repeat = 2))
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1))
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_LEFT, canZap = false))

        // ACTION_UP swallowed to prevent VOD OnCommitPreviewSeek firing
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_LEFT, action = KeyEvent.ACTION_UP))
        assertEquals(IptvRemoteKeyAction.CONSUME_NOOP, resolve(KeyEvent.KEYCODE_DPAD_RIGHT, action = KeyEvent.ACTION_UP))
    }

    @Test
    fun passesThroughWhenVodOrAnyUiOverlayIsVisible() {
        // VOD playback: 100% untouched
        assertEquals(
            IptvRemoteKeyAction.PASS_THROUGH,
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(false, true, false, false, false, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            IptvRemoteKeyAction.PASS_THROUGH,
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(false, true, false, false, false, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_DOWN, 0),
        )

        // Control bar / drawer / other overlay open: D-pad navigation passes through
        assertEquals(
            IptvRemoteKeyAction.PASS_THROUGH,
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(true, true, controlsVisible = true, false, false, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            IptvRemoteKeyAction.PASS_THROUGH,
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(true, true, false, drawerVisible = true, false, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            IptvRemoteKeyAction.PASS_THROUGH,
            IptvLiveRemoteKeyPolicy.resolveKeyEvent(true, true, false, false, anyOtherOverlayOpen = true, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_DOWN, 0),
        )
    }
}
