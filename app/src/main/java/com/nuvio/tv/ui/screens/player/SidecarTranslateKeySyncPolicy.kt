package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslatePolicy

internal object SidecarTranslateKeySyncPolicy {
    enum class KeySyncAction {
        KEEP_EXISTING_SESSION,
        RESTART_WITH_NEW_KEY,
        DISABLE_TARGET_INDONESIAN,
        IGNORE,
    }

    fun decideOnCommittedSidecar(
        activeIsEmbedded: Boolean,
        activeEnabled: Boolean,
        activeKey: String?,
        expectedCurrentUrl: String,
        newUrl: String,
        resolvedSourceLang: String?,
    ): KeySyncAction {
        if (activeIsEmbedded || activeKey != expectedCurrentUrl) return KeySyncAction.IGNORE
        if (newUrl == expectedCurrentUrl) return KeySyncAction.KEEP_EXISTING_SESSION
        if (SubtitleTranslatePolicy.isIndonesianLanguage(resolvedSourceLang)) {
            return KeySyncAction.DISABLE_TARGET_INDONESIAN
        }
        return if (activeEnabled) {
            KeySyncAction.RESTART_WITH_NEW_KEY
        } else {
            KeySyncAction.IGNORE
        }
    }
}
