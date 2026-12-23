package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.ui.futaber.futaberAppLockPasswordError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.cutText

class CompatAppStateSettingsTest {
    @Test
    fun theRootSchemaIsUnchangedWithoutAnAppStateStore() {
        assertEquals(toshiakiRootSettingsGroups("8.5"), toshiakiRootSettingsGroups("8.5", includeAppStateEntries = false))
        val extras = toshiakiRootSettingsGroups("8.5").first { it.first == "ふたちゃ拡張" }.second
        assertTrue(extras.none { it.preferenceKey == "appLock" || it.preferenceKey == "appIcon" })
    }

    @Test
    fun theLockAndIconRowsJoinTheFutachaExtensionsRightAfterThePrivacyRow() {
        val groups = toshiakiRootSettingsGroups("8.5", includeAppStateEntries = true)
        assertEquals(toshiakiRootSettingsGroups("8.5").map { it.first }, groups.map { it.first })
        // Every other group is exactly as it was.
        toshiakiRootSettingsGroups("8.5").zip(groups).filter { it.first.first != "ふたちゃ拡張" }.forEach { (a, b) -> assertEquals(a, b) }
        val extras = groups.first { it.first == "ふたちゃ拡張" }.second
        val privacy = extras.indexOfFirst { it.route == "privacy" }
        assertEquals(listOf("起動ロック", "アプリアイコン"), extras.subList(privacy + 1, privacy + 3).map { it.title })
        assertEquals(toshiakiRootSettingsGroups("8.5").first { it.first == "ふたちゃ拡張" }.second.size + 2, extras.size)
        // Asking twice does not add the rows twice.
        assertEquals(groups, toshiakiRootSettingsGroups("8.5", includeAppStateEntries = true))
    }

    @Test
    fun theRowsAreNeitherSwitchesNorValueRowsAndTheirKeysDoNotClash() {
        toshiakiAppStateEntries().forEach { entry ->
            assertFalse(toshiakiIsBooleanPreference("root", entry), entry.title)
            assertTrue(toshiakiPreferenceOptions("root", entry).isEmpty(), entry.title)
            assertEquals(entry.preferenceKey, ToshiakiAppStateSetting.fromPreferenceKey(entry.preferenceKey)?.preferenceKey)
        }
        val all = toshiakiRootSettingsGroups("8.5", includeAppStateEntries = true).flatMap { it.second }.map { it.preferenceKey }
        assertEquals(all.size, all.toSet().size)
        assertNull(ToshiakiAppStateSetting.fromPreferenceKey("mode"))
    }

    @Test
    fun passwordRulesAndWordingMatchTheOtherModes() {
        listOf("" to "", "abc" to "abc", "abcd" to "abce", "abcd" to "abcd", "a".repeat(256) to "a".repeat(256), "a".repeat(257) to "a".repeat(257)).forEach { (p, c) ->
            assertEquals(futaberAppLockPasswordError(p, c), toshiakiAppLockPasswordError(p, c), "$p/$c")
        }
        assertEquals("4文字以上で入力してください。", toshiakiAppLockPasswordError("abc", "abc"))
        assertEquals("確認用パスワードが一致しません。", toshiakiAppLockPasswordError("abcd", "abce"))
        assertNull(toshiakiAppLockPasswordError("abcd", "abcd"))
    }

    @Test
    fun takeCharsNeverCutsASurrogatePair() {
        assertEquals("abc", "abcdef".cutText(3))
        assertEquals("ab", "ab😀".cutText(3))
        assertEquals("ab😀", "ab😀".cutText(4))
        assertEquals("", "abc".cutText(0))
    }

    @Test
    fun summariesSayWhatIsSetAndOnlyTheTwoSharedIconsAreOffered() {
        assertEquals("有効・起動時にパスワードを要求", ToshiakiAppStateSettingsState(true, AppIconVariant.Current).summary(ToshiakiAppStateSetting.AppLock))
        assertEquals("無効・パスワードを設定すると起動時にロック", ToshiakiAppStateSettingsState(false, AppIconVariant.Current).summary(ToshiakiAppStateSetting.AppLock))
        assertEquals("クラシック", ToshiakiAppStateSettingsState(false, AppIconVariant.Classic).summary(ToshiakiAppStateSetting.AppIcon))
        assertEquals(listOf(AppIconVariant.Current, AppIconVariant.Classic), TOSHIAKI_OFFERED_APP_ICONS)
    }

    @Test
    fun theAiCommandRejectionNamesThePageThatNowHasTheSwitch() {
        assertTrue("AI・補助機能" in TOSHIAKI_AI_COMMANDS_DISABLED_MESSAGE)
        assertFalse("ふたちゃモード" in TOSHIAKI_AI_COMMANDS_DISABLED_MESSAGE)
    }
}
