package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.valoser.futacha.shared.state.APP_LOCK_DEVICE_CREDENTIAL_MARKER
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.AppLockDeviceCredential
import com.valoser.futacha.shared.ui.FutachaAppLockScreen
import com.valoser.futacha.shared.ui.LocalAppLockDeviceCredentialFactory
import com.valoser.futacha.shared.ui.LocalAppLockStateStore
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test

/**
 * Phase 14 stage 1 (design 3-1): the first whole-screen picture, to see whether Roborazzi works with this build's
 * Kotlin, AGP and Compose versions before the 80-120 screens are written.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class ScreenshotTrialTest {
    @get:Rule val compose = createComposeRule()

    private class Never : AppLockDeviceCredential {
        override fun isDeviceSecure() = true
        override suspend fun authenticate(): Boolean = false
    }

    @Test fun theLockScreen() {
        val store = AppStateStore(FakePlatformStateStorage())
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(
                LocalAppLockStateStore provides store,
                LocalAppLockDeviceCredentialFactory provides { _ -> Never() },
            ) {
                FutachaAppLockScreen(passwordHash = APP_LOCK_DEVICE_CREDENTIAL_MARKER, onUnlocked = {})
            }
        }}
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/trial-lock-screen.png")
    }
}
