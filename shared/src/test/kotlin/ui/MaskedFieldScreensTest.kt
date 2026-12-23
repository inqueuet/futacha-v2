package com.valoser.futacha.shared.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MAX_LENGTH
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsLinkCallbacks
import com.valoser.futacha.shared.ui.board.settings.GlobalSettingsSecuritySection
import com.valoser.futacha.shared.ui.futaber.FutaberAppLockDialog
import com.valoser.futacha.shared.ui.futaber.FutaberPostSettings
import com.valoser.futacha.shared.ui.futaber.FutaberPostSettingsScreen
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiAppStateSetting
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiAppStateSettingDialogs
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiAppStateSettingsState
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostDraftState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Every masked field (the app lock passwords of each mode, the delete keys) tells a refused over-long paste and sets
 * nothing until it is entered again within the limit: the masked text cannot be seen, so a silent refusal saved what
 * was there before as if it were what was pasted. The API key editor and the device-credential form have their own tests.
 */
@RunWith(RobolectricTestRunner::class)
class MaskedFieldScreensTest {
    @get:Rule val compose = createComposeRule()

    private val max = APP_LOCK_PASSWORD_MAX_LENGTH
    private val good = "good-pass-1"
    private val refusal = maskedInputRefusal(max)

    @Test fun theFutaberLockSetsNothingWhileAPasteIsRefused() {
        val set = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { FutaberAppLockDialog(false, { set += it }, { }, { }) } }}
        // A valid pair first, then a refused paste over the password: the earlier one is not set in its place.
        compose.onNodeWithTag("futaber-lock-password").performTextInput(good)
        compose.onNodeWithTag("futaber-lock-confirmation").performTextInput(good)
        compose.onNodeWithTag("futaber-lock-password").performTextReplacement("a".repeat(max + 1))
        compose.onNodeWithText(refusal).assertExists()
        compose.onNodeWithTag("futaber-lock-save").performClick()
        assertEquals(emptyList<String>(), set)
        compose.onNodeWithTag("futaber-lock-password").performTextReplacement(good)
        compose.onNodeWithTag("futaber-lock-save").performClick()
        assertEquals(listOf(good), set)
    }

    @Test fun theToshiakiLockSetsNothingWhileAPasteIsRefused() {
        val store = AppStateStore(FakePlatformStateStorage())
        var dismissed = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                ToshiakiAppStateSettingDialogs(store, ToshiakiAppStateSetting.AppLock,
                    ToshiakiAppStateSettingsState(false, AppIconVariant.Current)) { dismissed++ }
            }
        }}
        compose.onNodeWithTag("compat-lock-password").performTextInput(good)
        compose.onNodeWithTag("compat-lock-confirmation").performTextInput(good)
        compose.onNodeWithTag("compat-lock-confirmation").performTextReplacement("a".repeat(max + 1))
        compose.onNodeWithText(refusal).assertExists()
        compose.onNodeWithTag("compat-lock-save").performClick()
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertNull(runBlocking { store.appLockPasswordHash.first() })
        compose.onNodeWithTag("compat-lock-confirmation").performTextReplacement(good)
        compose.onNodeWithTag("compat-lock-save").performClick()
        compose.waitUntil(5_000) { dismissed == 1 }
    }

    @Test fun theSettingsLockSetsNothingWhileAPasteIsRefused() {
        val set = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                GlobalSettingsSecuritySection(false, { set += it; true }, { true }, emptyList(), GlobalSettingsLinkCallbacks(onEntrySelected = { }))
            }
        }}
        compose.onNodeWithText("プライバシー・セキュリティ").performClick()
        compose.onNodeWithTag("global-lock-password").performTextInput(good)
        compose.onNodeWithTag("global-lock-confirmation").performTextInput(good)
        compose.onNodeWithTag("global-lock-password").performTextReplacement("a".repeat(max + 1))
        compose.onNodeWithText(refusal).assertExists()
        compose.onNodeWithText("有効にする").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), set)
        compose.onNodeWithTag("global-lock-password").performTextReplacement(good)
        compose.onNodeWithText("有効にする").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { set == listOf(good) }
    }

    @Test fun theFutaberDeleteKeyKeepsTheSavedOneAndTellsARefusal() {
        val saved = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MaterialTheme {
                FutaberPostSettingsScreen(FutaberPostSettings(), "old", { _, _, _ -> }, { saved += it }, { }, { })
            }
        }}
        compose.onNodeWithTag("futaber-post-deletekey").performTextReplacement("k".repeat(21))
        compose.onNodeWithTag("futaber-post-deletekey-refused").assertExists()
        assertEquals(emptyList<String>(), saved)
        compose.onNodeWithTag("futaber-post-deletekey").performTextReplacement("new")
        compose.onNodeWithTag("futaber-post-deletekey-refused").assertDoesNotExist()
        assertEquals(listOf("new"), saved)
    }

    @Test fun theToshiakiDeleteKeyBlocksTheSendWhileARefusalStands() {
        val draft = ToshiakiPostDraftState(ClassicReplyDraft(tabKey = "t", updatedAtEpochMillis = 0L))
        draft.editDeleteKey("abc")
        draft.editDeleteKey("k".repeat(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH + 1))
        assertEquals("abc", draft.deleteKey)
        assertEquals(maskedInputRefusal(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH), draft.deleteKeyRefusal)
        assertEquals(draft.deleteKeyRefusal, draft.whyNotSendable { null })
        draft.editDeleteKey("k".repeat(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH))
        assertNull(draft.deleteKeyRefusal)
        assertNull(draft.whyNotSendable { null })
        assertEquals("other", draft.whyNotSendable { "other" })
    }
}
