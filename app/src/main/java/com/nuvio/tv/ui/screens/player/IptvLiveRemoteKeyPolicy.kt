package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent

enum class IptvRemoteKeyAction {
    PASS_THROUGH,
    CONSUME_NOOP,
    ZAP_PREVIOUS,
    ZAP_NEXT,
    OPEN_CHANNEL_DRAWER,
    SHOW_CONTROL_BAR,
}

object IptvLiveRemoteKeyPolicy {
    fun resolveKeyEvent(
        isIptvLiveSession: Boolean,
        canZap: Boolean,
        controlsVisible: Boolean,
        drawerVisible: Boolean,
        anyOtherOverlayOpen: Boolean,
        keyCode: Int,
        action: Int,
        repeatCount: Int,
    ): IptvRemoteKeyAction {
        if (!isIptvLiveSession || controlsVisible || drawerVisible || anyOtherOverlayOpen) {
            return IptvRemoteKeyAction.PASS_THROUGH
        }

        if (action == KeyEvent.ACTION_UP) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                -> IptvRemoteKeyAction.CONSUME_NOOP
                else -> IptvRemoteKeyAction.PASS_THROUGH
            }
        }

        if (action != KeyEvent.ACTION_DOWN) {
            return IptvRemoteKeyAction.PASS_THROUGH
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (repeatCount == 0 && canZap) IptvRemoteKeyAction.ZAP_PREVIOUS else IptvRemoteKeyAction.CONSUME_NOOP
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (repeatCount == 0 && canZap) IptvRemoteKeyAction.ZAP_NEXT else IptvRemoteKeyAction.CONSUME_NOOP
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> if (repeatCount == 0) IptvRemoteKeyAction.OPEN_CHANNEL_DRAWER else IptvRemoteKeyAction.CONSUME_NOOP
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            -> IptvRemoteKeyAction.SHOW_CONTROL_BAR
            KeyEvent.KEYCODE_CHANNEL_UP ->
                if (repeatCount == 0 && canZap) IptvRemoteKeyAction.ZAP_NEXT else IptvRemoteKeyAction.CONSUME_NOOP
            KeyEvent.KEYCODE_CHANNEL_DOWN ->
                if (repeatCount == 0 && canZap) IptvRemoteKeyAction.ZAP_PREVIOUS else IptvRemoteKeyAction.CONSUME_NOOP
            else -> IptvRemoteKeyAction.PASS_THROUGH
        }
    }
}
