package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.*
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

class CompatFv1820SettingsTest {
    private fun prefs(vararg pairs: Pair<String, String>) =
        pairs.associate { (key, value) -> classicPreferenceStorageKey("viewer", key) to value }

    @Test fun theViewerDefaultsAreFutabaViewer1820sAndAutoplayStaysOff() {
        val behaviour = toshiakiViewerBehaviour(emptyMap(), autoPlayByDefault = false)
        assertTrue(behaviour.tapTogglesToolbar)
        assertTrue(behaviour.videoOptions.controlsFollowChrome)
        // 「自動で隠す」 OFF: the panel stays until a tap.
        assertEquals(0, behaviour.videoOptions.controlsAutoHideMillis)
        assertFalse(behaviour.videoOptions.autoPlay)
        // reference app plays a video over and over.
        assertTrue(behaviour.videoOptions.loop)
    }

    @Test fun futachasSharedViewerKeepsItsOwnPlayerUntilASwitchIsSaved() {
        val unsaved = toshiakiViewerBehaviour(emptyMap(), reference = false, autoPlayByDefault = false)
        assertTrue(unsaved.tapTogglesToolbar)
        assertFalse(unsaved.videoOptions.loop)
        assertNull(unsaved.videoOptions.controlsAutoHideMillis)
        assertFalse(unsaved.videoOptions.controlsFollowChrome)
        assertFalse(unsaved.videoOptions.autoPlay)
        assertEquals(3_500, toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY to "ON"), reference = false).videoOptions.controlsAutoHideMillis)
        assertEquals(0, toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY to "OFF"), reference = false).videoOptions.controlsAutoHideMillis)
        assertTrue(toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY to "ON"), reference = false).videoOptions.controlsFollowChrome)
        assertFalse(toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY to "OFF"), reference = false).tapTogglesToolbar)
    }

    @Test fun anUnsavedAutoplayKeepsThePlatformsOwnAndASavedOneWins() {
        // The desktop's player starts by itself when nothing is saved, as it did before.
        assertTrue(toshiakiViewerBehaviour(emptyMap(), autoPlayByDefault = true).videoOptions.autoPlay)
        assertFalse(toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY to "OFF"), autoPlayByDefault = true).videoOptions.autoPlay)
        assertFalse(toshiakiViewerBehaviour(emptyMap(), autoPlayByDefault = false).videoOptions.autoPlay)
    }

    @Test fun eachViewerSwitchChangesOnlyItsOwnBehaviour() {
        val off = toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY to "OFF"))
        assertFalse(off.tapTogglesToolbar)
        assertFalse(off.videoOptions.controlsFollowChrome)
        val hide = toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY to "ON"))
        assertEquals(3_500, hide.videoOptions.controlsAutoHideMillis)
        assertTrue(toshiakiViewerBehaviour(prefs(TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY to "ON")).videoOptions.autoPlay)
    }

    @Test fun theViewerSettingsSitUnderBrowsingAfterThePreloadAsSwitches() {
        val browsing = toshiakiSettingsGroups("viewer").first { it.first == "閲覧" }.second
        assertEquals(
            listOf("viewerPreloadMode", TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY, TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY, TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY,
                TOSHIAKI_VIEWER_VIDEO_END_KEY),
            browsing.map { it.preferenceKey }
        )
        // may 1449285572: the last row is a choice (モードの既定／繰り返す／1回で止める), the others switches.
        browsing.drop(1).dropLast(1).forEach { assertTrue(toshiakiIsBooleanPreference("viewer", it), it.title) }
        assertEquals(listOf("ON", "OFF", "OFF"), browsing.drop(1).dropLast(1).map { it.summary })
    }

    @Test fun theReplyMenuSizeFollows1820AndNeverLeavesTheScreen() {
        assertEquals(ToshiakiPostMenuSize(300f, 50f, 1f), toshiakiPostMenuSize(100, 400f))
        val big = toshiakiPostMenuSize(200, 800f)
        assertEquals(450f, big.widthDp)
        assertEquals(100f, big.cellHeightDp)
        assertTrue(big.fontScale > 1f)
        // A 360dp phone: 16dp each side.
        assertEquals(328f, toshiakiPostMenuSize(200, 360f).widthDp)
        assertEquals(87.5f, toshiakiPostMenuSize(175, 360f).cellHeightDp)
    }

    @Test fun theReplyMenuSizeIsStoredLike1820AndShownAsItsLabel() {
        val entry = toshiakiSettingsGroups("thread").flatMap { it.second }.first { it.preferenceKey == TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY }
        assertEquals(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_OPTIONS, toshiakiPreferenceOptions("thread", entry))
        assertEquals("175", toshiakiPreferenceStoredValue(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY, "175%"))
        assertEquals("100", toshiakiPreferenceStoredValue(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY, "標準"))
        assertEquals("150%", toshiakiPreferenceDisplayValue(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY, "150"))
        assertEquals("標準", toshiakiPreferenceDisplayValue(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY, "junk"))
        val display = toshiakiSettingsGroups("thread").first { it.first == "画面表示" }.second.map { it.preferenceKey }
        assertEquals(TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY, display.last())
    }
}
