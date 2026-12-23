package com.valoser.futacha.shared.ui

import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Gemini 12-07 r2 R2-H4: the stop screen's app lock stood in for FutachaApp without the protection it gives.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class AppLockSnapshotProtectedWhileShownTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theWindowIsSecureWhileShownAndNotAfter() {
        var shown by mutableStateOf(true)
        var activity: Activity? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            activity = LocalView.current.context as? Activity
            if (shown) AppLockSnapshotProtectedWhileShown()
        }}
        compose.waitForIdle()
        val window = assertNotNull(activity).window
        assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0, "secure while shown")
        shown = false
        compose.waitForIdle()
        assertFalse(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0, "as it was after")
    }
}
