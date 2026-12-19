package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The watch's preferences files are never opened on the main thread (2026-12-15). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchPreferencesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun openingOnTheMainThreadIsRefused() {
        val refused = runCatching { WatchPreferences.open(context, "futacha_test_prefs") }.exceptionOrNull()
        assertTrue("refused: $refused", refused is IllegalStateException)
    }

    @Test fun theSuspendingReadRunsOffTheCaller() = runBlocking {
        val main = Thread.currentThread()
        val (thread, value) = WatchPreferences.read(context, "futacha_test_prefs") { Thread.currentThread() to it.getInt("x", 3) }
        assertTrue(thread !== main)
        assertEquals(3, value)
    }
}
