package com.valoser.futacha

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The saved-thread viewer draws its page on white in dark mode too; its bars must then carry dark icons, or the clock
 * and the battery vanish into the page. The automatic style it had followed the system's dark mode instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "night")
class SavedHtmlViewerBarsTest {
    private fun inDarkMode(style: () -> SystemBarStyle): Activity {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.enableEdgeToEdge(statusBarStyle = style(), navigationBarStyle = style())
        return activity
    }

    private fun Activity.darkStatusIcons() = WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars

    @Test @Config(sdk = [26]) fun theViewersBarsShowDarkIconsInDarkModeOnApi26() = theViewersBarsShowDarkIcons()

    @Test @Config(sdk = [34]) fun theViewersBarsShowDarkIconsInDarkModeOnApi34() = theViewersBarsShowDarkIcons()

    private fun theViewersBarsShowDarkIcons() {
        val activity = inDarkMode(::savedHtmlBarStyle)
        assertTrue("dark status icons on the white page", activity.darkStatusIcons())
        @Suppress("DEPRECATION")
        assertEquals("the status bar is the page's white", SAVED_HTML_BACKGROUND, activity.window.statusBarColor)
    }

    @Test @Config(sdk = [34]) fun theAutomaticStyleTheViewerHadLosesTheIconsInDarkMode() {
        val activity = inDarkMode { SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) }
        assertFalse("light icons on the white page: the earlier code", activity.darkStatusIcons())
    }

    @Test fun theViewerUsesItsOwnBarsAndItsOwnBackground() {
        val source = listOf("app-android", "../app-android")
            .map { java.io.File("$it/src/main/java/com/valoser/futacha/SavedHtmlViewerActivity.kt") }.first { it.isFile }.readText()
        assertTrue(Regex("""enableEdgeToEdge\(\s*statusBarStyle = savedHtmlBarStyle\(\),\s*navigationBarStyle = savedHtmlBarStyle\(\)\s*\)""").containsMatchIn(source))
        assertTrue("setBackgroundColor(SAVED_HTML_BACKGROUND)" in source)
        assertFalse("no other fixed background", Regex("""setBackgroundColor\(Color\.""").containsMatchIn(source))
    }
}
