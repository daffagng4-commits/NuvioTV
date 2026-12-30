package com.nuvio.tv.ui.screens.player.subtranslate

import com.nuvio.tv.ui.screens.player.SidecarTranslateKeySyncPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class SidecarTranslateKeySyncPolicyTest {

    @Test
    fun keepsExistingSessionWhenAutoSyncRetimesSameUrl() {
        val action = SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
            activeIsEmbedded = false,
            activeEnabled = true,
            activeKey = "https://subs.example/en-1.srt",
            expectedCurrentUrl = "https://subs.example/en-1.srt",
            newUrl = "https://subs.example/en-1.srt",
            resolvedSourceLang = "en",
        )
        assertEquals(SidecarTranslateKeySyncPolicy.KeySyncAction.KEEP_EXISTING_SESSION, action)
    }

    @Test
    fun restartsTranslationWhenAutoSyncSwitchesToAnotherEnglishSubtitle() {
        val action = SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
            activeIsEmbedded = false,
            activeEnabled = true,
            activeKey = "https://subs.example/en-1.srt",
            expectedCurrentUrl = "https://subs.example/en-1.srt",
            newUrl = "https://subs.example/en-2.srt",
            resolvedSourceLang = "eng",
        )
        assertEquals(SidecarTranslateKeySyncPolicy.KeySyncAction.RESTART_WITH_NEW_KEY, action)
    }

    @Test
    fun disablesTranslationWhenAutoSyncSwitchesToIndonesianSubtitle() {
        val action = SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
            activeIsEmbedded = false,
            activeEnabled = true,
            activeKey = "https://subs.example/en-1.srt",
            expectedCurrentUrl = "https://subs.example/en-1.srt",
            newUrl = "https://subs.example/id-1.srt",
            resolvedSourceLang = "id",
        )
        assertEquals(SidecarTranslateKeySyncPolicy.KeySyncAction.DISABLE_TARGET_INDONESIAN, action)
    }

    @Test
    fun ignoresWhenEmbeddedOrExpectedKeyDoesNotMatchActiveKey() {
        assertEquals(
            SidecarTranslateKeySyncPolicy.KeySyncAction.IGNORE,
            SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
                activeIsEmbedded = true,
                activeEnabled = true,
                activeKey = "https://subs.example/en-1.srt",
                expectedCurrentUrl = "https://subs.example/en-1.srt",
                newUrl = "https://subs.example/en-2.srt",
                resolvedSourceLang = "en",
            ),
        )
        assertEquals(
            SidecarTranslateKeySyncPolicy.KeySyncAction.IGNORE,
            SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
                activeIsEmbedded = false,
                activeEnabled = true,
                activeKey = "https://subs.example/other.srt",
                expectedCurrentUrl = "https://subs.example/en-1.srt",
                newUrl = "https://subs.example/en-2.srt",
                resolvedSourceLang = "en",
            ),
        )
    }
}
