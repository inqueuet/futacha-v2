package com.valoser.futacha

import android.os.Build
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice

/*
 * The software keyboard as it really stands on the screen, for the tests that promise something "with the keyboard up".
 * A test's own typing needs no keyboard, so a test that only taps a field and types tries the screen without one and
 * passes: it asks here first (DeviceTestHelpersArchitectureTest).
 */

/** The keyboard's top edge in screen pixels, from whichever of the app's windows has it, or null when none is shown. */
internal fun keyboardTopOnScreen(): Float? {
    var top: Float? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val windows: List<View> = if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews().reversed()
        else ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).map { it.window.decorView }
        top = windows.firstNotNullOfOrNull { view ->
            val insets = view.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it, view) }
            val height = insets?.takeIf { it.isVisible(WindowInsetsCompat.Type.ime()) }?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            if (height <= 0) null else (IntArray(2).also { view.getLocationOnScreen(it) }[1] + view.height - height).toFloat()
        }
    }
    return top
}

/** True while the keyboard is shown, by a window of the app that has it or by the system's own answer. */
internal fun keyboardShown(): Boolean = keyboardTopOnScreen() != null ||
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        .executeShellCommand("dumpsys input_method").lineSequence().any { it.trim() == "mInputShown=true" }

/** Waits until the keyboard is shown; fails the test when it never is. */
internal fun ComposeTestRule.awaitKeyboard(timeoutMillis: Long = 10_000) {
    waitUntil("the keyboard is shown", timeoutMillis) { keyboardShown() }
    waitForIdle()
}

/** Waits until the keyboard has risen and stands still, and returns its top edge in screen pixels. */
internal fun ComposeTestRule.awaitRisenKeyboard(timeoutMillis: Long = 10_000): Float {
    awaitStill("the keyboard", timeoutMillis) { keyboardTopOnScreen() }
    return checkNotNull(keyboardTopOnScreen()) { "the keyboard went away" }
}

internal fun ComposeTestRule.awaitNoKeyboard(timeoutMillis: Long = 5_000) {
    waitUntil("the keyboard is gone", timeoutMillis) { !keyboardShown() }
    waitForIdle()
}

/**
 * Waits until the keyboard is up and [node] has kept its place for 300 ms: a rising keyboard moves the buttons, and a tap
 * sent meanwhile lands where the button was.
 */
internal fun ComposeTestRule.awaitKeyboardAndStillness(node: () -> SemanticsNodeInteraction) {
    awaitKeyboard()
    awaitStillness(node)
}

/** Waits until [node] has kept its place for 300 ms. */
internal fun ComposeTestRule.awaitStillness(node: () -> SemanticsNodeInteraction) {
    awaitStill<Rect>("the button", 10_000) { node().fetchSemanticsNode().boundsInWindow }
}

/** Waits until [place] has given the same answer, not null, for 300 ms. */
private fun <T : Any> ComposeTestRule.awaitStill(what: String, timeoutMillis: Long, place: () -> T?) {
    var last: T? = null
    var since = 0L
    waitUntil("$what stands still", timeoutMillis) {
        val now = android.os.SystemClock.uptimeMillis()
        val seen = place()
        if (seen != last) { last = seen; since = now }
        seen != null && now - since >= 300
    }
    waitForIdle()
}
