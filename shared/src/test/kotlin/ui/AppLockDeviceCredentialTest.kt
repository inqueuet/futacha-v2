package com.valoser.futacha.shared.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.valoser.futacha.shared.state.APP_LOCK_DEVICE_CREDENTIAL_MARKER
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.buildSettingsRecoveryNoticeMessage
import com.valoser.futacha.shared.state.recoverDamagedPreferences
import com.valoser.futacha.shared.state.sanitizeAppLockPasswordHash
import com.valoser.futacha.shared.state.verifyAppLockPassword
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Owner 2026-12-07 (external review 1): a damaged settings file that lost the app lock's password no longer opens the
 * app. The lock stays set (the marker); its screen asks for the device's screen lock, then a new password. A device
 * without a screen lock is unlocked with a notice, as before.
 */
@RunWith(RobolectricTestRunner::class)
class AppLockDeviceCredentialTest {
    @get:Rule val compose = createComposeRule()

    private class FakeCredential(var secure: Boolean = true, var answer: Boolean = true) : AppLockDeviceCredential {
        var asked = 0
        override fun isDeviceSecure() = secure
        override suspend fun authenticate(): Boolean { asked++; return answer }
    }

    private fun entry(key: String, value: String): ByteArray {
        fun lengthDelimited(field: Int, body: ByteArray) = byteArrayOf(((field shl 3) or 2).toByte(), body.size.toByte()) + body
        val stringValue = lengthDelimited(5, value.encodeToByteArray())
        return lengthDelimited(1, lengthDelimited(1, key.encodeToByteArray()) + lengthDelimited(2, stringValue))
    }

    @Test fun aLostPasswordKeepsTheLockSetAsTheMarker() {
        val damaged = entry("boards_json", "[]") + entry(APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY, "sha256-v1;broken;0000")
        val recovery = recoverDamagedPreferences(damaged)
        assertTrue(recovery.appLockPasswordLost)
        val stored = (recovery.values[APP_LOCK_PASSWORD_HASH_PREFERENCE_KEY] as com.valoser.futacha.shared.state.RecoveredPreference.StringValue).value
        assertEquals(APP_LOCK_DEVICE_CREDENTIAL_MARKER, stored)
        // The lock counts as set everywhere, and no password opens it.
        assertEquals(APP_LOCK_DEVICE_CREDENTIAL_MARKER, sanitizeAppLockPasswordHash(stored))
        assertFalse(verifyAppLockPassword("1234", stored))
        assertFalse(verifyAppLockPassword(APP_LOCK_DEVICE_CREDENTIAL_MARKER, stored))
        // A marker the next damage cannot read is the marker again.
        val again = recoverDamagedPreferences(byteArrayOf(0x0A, 0x7F) + APP_LOCK_DEVICE_CREDENTIAL_MARKER.encodeToByteArray())
        assertTrue(again.appLockPasswordLost)
        val message = buildSettingsRecoveryNoticeMessage(1, appLockPasswordLost = true, backupFileName = null)
        assertTrue("本体の画面ロックで確認したあと、新しいパスワードを設定してください" in message, message)
    }

    private fun show(store: AppStateStore, credential: FakeCredential?, onUnlocked: () -> Unit) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(
                LocalAppLockStateStore provides store,
                LocalAppLockDeviceCredentialFactory provides { _ -> credential },
            ) {
                FutachaAppLockScreen(passwordHash = APP_LOCK_DEVICE_CREDENTIAL_MARKER, onUnlocked = onUnlocked)
            }
        }}
    }

    @Test fun theDeviceLockThenANewPasswordOpensTheApp() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = FakeCredential()
        var unlocked = 0
        show(store, credential) { unlocked++ }
        compose.waitUntil(5_000) { credential.asked == 1 }
        compose.onNodeWithTag("app-lock-new-password").performTextInput("abcd1234")
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput("abcd12")
        compose.onNodeWithTag("app-lock-new-password-set").assertIsNotEnabled()
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput("34")
        compose.onNodeWithTag("app-lock-new-password-set").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { unlocked == 1 }
        val hash = runBlocking { store.appLockPasswordHash.first() }
        assertTrue(verifyAppLockPassword("abcd1234", hash), "the new password is the lock")
    }

    /**
     * Two pasted passwords alike in their first 256 units are not "the same": a paste past the limit is refused whole,
     * so the field keeps what it had and nothing is set. Before, both were cut to 256 and the lock was set to the cut.
     */
    @Test fun aPastePastTheLimitIsRefusedWholeNotCutToMatch() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = FakeCredential()
        show(store, credential) { }
        compose.waitUntil(5_000) { credential.asked == 1 }
        val max = com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MAX_LENGTH
        val start = "a".repeat(max)
        compose.onNodeWithTag("app-lock-new-password").performTextInput(start + "x")
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput(start + "y")
        // Both refused: empty, so nothing can be set.
        compose.onNodeWithTag("app-lock-new-password-set").assertIsNotEnabled()
        // At the limit the edit is taken as it is.
        compose.onNodeWithTag("app-lock-new-password").performTextInput(start)
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput(start)
        compose.onNodeWithTag("app-lock-new-password-set").assertIsEnabled()
        // One more unit is refused and leaves the field as it was; the person, who cannot see the masked text, is told,
        // and nothing is set until the field is entered again within the limit.
        compose.onNodeWithTag("app-lock-new-password").performTextInput("z")
        compose.onNodeWithText(com.valoser.futacha.shared.ui.maskedInputRefusal(max)).assertExists()
        compose.onNodeWithTag("app-lock-new-password-set").assertIsNotEnabled()
        compose.onNodeWithTag("app-lock-new-password").performTextReplacement(start)
        compose.onNodeWithText(com.valoser.futacha.shared.ui.maskedInputRefusal(max)).assertDoesNotExist()
        compose.onNodeWithTag("app-lock-new-password-set").assertIsEnabled()
    }

    @Test fun laterOpensTheAppWithTheLockOff() {
        val store = AppStateStore(FakePlatformStateStorage())
        var unlocked = 0
        show(store, FakeCredential()) { unlocked++ }
        compose.onNodeWithTag("app-lock-new-password-later").performClick()
        compose.waitUntil(5_000) { unlocked == 1 }
        assertNull(runBlocking { store.appLockPasswordHash.first() })
    }

    @Test fun aFailedDeviceCheckKeepsTheAppLocked() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = FakeCredential(answer = false)
        var unlocked = 0
        show(store, credential) { unlocked++ }
        compose.waitUntil(5_000) { credential.asked == 1 }
        compose.onNodeWithText("確認できませんでした。もう一度お試しください。").assertExists()
        compose.onNodeWithTag("app-lock-device-credential").performClick()
        compose.waitUntil(5_000) { credential.asked == 2 }
        compose.waitForIdle()
        assertEquals(0, unlocked)
        compose.onNodeWithTag("app-lock-new-password").assertDoesNotExist()
    }

    @Test fun aDeviceWithoutAScreenLockIsUnlockedWithANotice() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = FakeCredential(secure = false)
        var unlocked = 0
        show(store, credential) { unlocked++ }
        compose.onNodeWithText(APP_LOCK_NO_SCREEN_LOCK_EXPLANATION).assertExists()
        assertEquals(0, credential.asked)
        assertEquals(0, unlocked)
        compose.onNodeWithTag("app-lock-no-screen-lock-ok").performClick()
        compose.waitUntil(5_000) { unlocked == 1 }
    }

    private fun failingHashStore() = AppStateStore(object : com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage() {
        override suspend fun updateAppLockPasswordHash(value: String) = throw IllegalStateException("disk full")
    })

    /** Audit 2026-12-08 G25: a new password that was not kept opened the app with no password and said nothing. */
    @Test fun aNewPasswordThatCannotBeSavedKeepsTheScreenAndSaysSo() {
        val credential = FakeCredential()
        var unlocked = 0
        show(failingHashStore(), credential) { unlocked++ }
        compose.waitUntil(5_000) { credential.asked == 1 }
        compose.onNodeWithTag("app-lock-new-password").performTextInput("abcd1234")
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput("abcd1234")
        compose.onNodeWithTag("app-lock-new-password-set").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(APP_LOCK_RECOVERY_SAVE_FAILED).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, unlocked)
        compose.onNodeWithTag("app-lock-new-password").assertExists()
    }

    /** Audit 2026-12-08 G25: turning the lock off that was not kept opened the app anyway. */
    @Test fun aLockThatCannotBeTurnedOffStaysAndSaysSo() {
        var unlocked = 0
        show(failingHashStore(), FakeCredential(secure = false)) { unlocked++ }
        compose.onNodeWithTag("app-lock-no-screen-lock-ok").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(APP_LOCK_RECOVERY_SAVE_FAILED).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, unlocked)
    }

    @Test fun withoutAWayToAskTheAppStaysLocked() {
        val store = AppStateStore(FakePlatformStateStorage())
        var unlocked = 0
        show(store, null) { unlocked++ }
        compose.onNodeWithText("本体の画面ロックで確認できませんでした。アプリを開き直してください。").assertExists()
        compose.waitForIdle()
        assertEquals(0, unlocked)
    }

    /**
     * Emulator 2026-12-08: the app's lock gate is composed outside the app tree's providers, so the screen had no
     * store and neither 「設定する」 nor 「あとで」 did anything. The gate now hands the store in.
     */
    @Test fun theAppsLockGateWithoutTheProviderStillSetsTheNewPassword() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = FakeCredential()
        var unlocked = 0
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalAppLockDeviceCredentialFactory provides { _ -> credential }) {
                FutachaAppLockGateContent(
                    gate = FutachaAppLockGate.Locked,
                    passwordHash = APP_LOCK_DEVICE_CREDENTIAL_MARKER,
                    onUnlocked = { unlocked++ },
                    onRetry = {},
                    deviceCredentialStore = store,
                )
            }
        }}
        compose.waitUntil(5_000) { credential.asked == 1 }
        compose.onNodeWithTag("app-lock-new-password").performTextInput("abcd1234")
        compose.onNodeWithTag("app-lock-new-password-confirm").performTextInput("abcd1234")
        compose.onNodeWithTag("app-lock-new-password-set").performClick()
        compose.waitUntil(10_000) { unlocked == 1 }
        assertTrue(verifyAppLockPassword("abcd1234", runBlocking { store.appLockPasswordHash.first() }))
    }

    @Test fun bothLockGatesInTheAppHandTheStoreIn() {
        val app = java.io.File("src/main/kotlin/ui/FutachaApp.kt").readText()
        assertEquals(2, Regex("FutachaAppLockGateContent\\(").findAll(app).count())
        assertEquals(2, Regex("deviceCredentialStore = stateStore").findAll(app).count())
    }
}
