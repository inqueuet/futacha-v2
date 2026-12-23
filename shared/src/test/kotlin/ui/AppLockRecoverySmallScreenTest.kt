package com.valoser.futacha.shared.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.valoser.futacha.shared.state.APP_LOCK_DEVICE_CREDENTIAL_MARKER
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

/**
 * Audit 2026-12-08 G28: the app lock's recovery card (device check, then a new password) did not scroll and kept no
 * room for the keyboard; on a phone held sideways 「設定する」 was below the screen and the app could not be opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w640dp-h300dp-land")
class AppLockRecoverySmallScreenTest {
    @get:Rule val compose = createComposeRule()

    private class AlwaysYes : AppLockDeviceCredential {
        var asked = 0
        override fun isDeviceSecure() = true
        override suspend fun authenticate(): Boolean { asked++; return true }
    }

    @Test fun theSetButtonCanBeReachedOnAShortScreen() {
        val store = AppStateStore(FakePlatformStateStorage())
        val credential = AlwaysYes()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(
                LocalAppLockStateStore provides store,
                LocalAppLockDeviceCredentialFactory provides { _ -> credential },
            ) {
                FutachaAppLockScreen(passwordHash = APP_LOCK_DEVICE_CREDENTIAL_MARKER, onUnlocked = {})
            }
        }}
        compose.waitUntil(5_000) { credential.asked == 1 }
        compose.waitForIdle()

        compose.onNodeWithTag("app-lock-new-password-set").performScrollTo().assertIsDisplayed()
    }
}
