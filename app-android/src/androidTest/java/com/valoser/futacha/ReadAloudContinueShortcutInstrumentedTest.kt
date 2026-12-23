package com.valoser.futacha

import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 11-6 (S-3): a reader that pauses leaves one "読み上げの続き" launcher shortcut that opens the thread through the
 * external link entry; reading to the end and leaving removes it. The static shortcuts are not touched.
 */
class ReadAloudContinueShortcutInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val url = "https://may.2chan.net/b/res/123.htm"
    private val handlers = ReadAloudMediaControl.Handlers({}, {}, {}, {}, {})
    private var registration: ReadAloudMediaControl.Registration? = null

    private fun dynamic() = ShortcutManagerCompat.getDynamicShortcuts(context).filter { it.id == "continue-reading" }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(condition())
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    @After fun cleanUp() {
        onMain { registration?.unregister() }
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("continue-reading"))
    }

    @Test fun pausingLeavesTheShortcutAndReadingToTheEndRemovesIt() {
        ReadAloudContinueShortcuts.install(context)
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("continue-reading"))
        val state = ReadAloudMediaControl.State("続き確認スレ", "may/b", isPlaying = true, index = 2, total = 10, threadUrl = url)
        onMain { registration = ReadAloudMediaControl.register(state, handlers) }
        onMain { registration!!.publish(state.copy(isPlaying = false)) }

        waitFor { dynamic().isNotEmpty() }
        val shortcut = dynamic().single()
        assertEquals("読み上げの続き", shortcut.shortLabel.toString())
        assertEquals("続き確認スレ", shortcut.longLabel.toString())
        val intent = shortcut.intent
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        assertEquals(ExternalIntentActivity::class.java.name, intent.component?.className)

        onMain { registration!!.publish(state.copy(index = 9)) }
        onMain { registration!!.unregister(); registration = null }
        waitFor { dynamic().isEmpty() }
    }

    // 12-8: the ふたちゃ mode's reader gives its post; the shortcut carries it for the thread-open entry.
    @Test fun theShortcutCarriesThePostBeingRead() {
        ReadAloudContinueShortcuts.install(context)
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("continue-reading"))
        val state = ReadAloudMediaControl.State("位置のスレ", "may/b", isPlaying = true, index = 2, total = 10, threadUrl = url, postId = "125")
        onMain { registration = ReadAloudMediaControl.register(state, handlers) }
        onMain { registration!!.publish(state.copy(isPlaying = false)) }
        waitFor { dynamic().isNotEmpty() }
        assertEquals("125", dynamic().single().intent.getStringExtra(EXTRA_READ_ALOUD_POST_ID))
        assertEquals("125", readAloudPostIdOf(dynamic().single().intent))

        // Paused again further on: the shortcut follows; and the lock's relabelling keeps the post.
        onMain { registration!!.publish(state.copy(index = 4, postId = "127")) }
        onMain { registration!!.publish(state.copy(index = 4, postId = "127", isPlaying = false)) }
        waitFor { dynamic().singleOrNull()?.intent?.getStringExtra(EXTRA_READ_ALOUD_POST_ID) == "127" }
        try {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(true); ReadAloudContinueShortcuts.titlesChanged(context)
            waitFor { dynamic().single().longLabel.toString() == "読み上げの続き" }
            assertEquals("127", dynamic().single().intent.getStringExtra(EXTRA_READ_ALOUD_POST_ID))
        } finally {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(false); ReadAloudContinueShortcuts.titlesChanged(context)
        }

        // A reader without a post (a frozen mode) leaves a shortcut without one.
        onMain { registration!!.unregister(); registration = null }
        val frozen = state.copy(postId = null)
        onMain { registration = ReadAloudMediaControl.register(frozen, handlers) }
        onMain { registration!!.publish(frozen.copy(isPlaying = false)) }
        waitFor { dynamic().singleOrNull()?.intent?.hasExtra(EXTRA_READ_ALOUD_POST_ID) == false }
    }

    // 12-8: a thread that leaves every mode's history loses its shortcut; another thread leaving changes nothing.
    @Test fun aThreadThatLeavesEveryHistoryLosesItsShortcut() = kotlinx.coroutines.runBlocking<Unit> {
        ReadAloudContinueShortcuts.install(context)
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("continue-reading"))
        val state = ReadAloudMediaControl.State("履歴のスレ", "may/b", isPlaying = true, index = 2, total = 10, threadUrl = url)
        onMain { registration = ReadAloudMediaControl.register(state, handlers) }
        onMain { registration!!.publish(state.copy(isPlaying = false)) }
        waitFor { dynamic().isNotEmpty() }

        // What the histories hold now, each time they change (spelled as the histories key it: the canonical URL).
        val histories = kotlinx.coroutines.channels.Channel<Set<String>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val other = url.replace("123", "456")
        val following = launch(kotlinx.coroutines.Dispatchers.Default) {
            ReadAloudContinueShortcuts.followHistory(context, histories.receiveAsFlow())
        }
        try {
            histories.send(setOf(url, other))
            // Seen in a history: the launcher's shortcut carries the mark, so its leaving is told also after a restart.
            waitFor { dynamic().singleOrNull()?.intent?.getBooleanExtra(EXTRA_CONTINUE_IN_HISTORY, false) == true }
            histories.send(setOf(url))
            Thread.sleep(500)
            assertEquals(url, dynamic().single().intent.dataString)
            histories.send(emptySet())
            waitFor { dynamic().isEmpty() }
        } finally {
            following.cancel()
        }
    }

    // Phase 11 audit: with the app lock on, the title of what was read must not be readable from the launcher.
    @Test fun withTheAppLockOnTheShortcutCarriesNoThreadTitle() {
        ReadAloudContinueShortcuts.install(context)
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("continue-reading"))
        try {
            val state = ReadAloudMediaControl.State("鍵の中のスレ", "may/b", isPlaying = true, index = 2, total = 10, threadUrl = url)
            onMain { registration = ReadAloudMediaControl.register(state, handlers) }
            onMain { registration!!.publish(state.copy(isPlaying = false)) }
            waitFor { dynamic().isNotEmpty() }
            assertEquals("鍵の中のスレ", dynamic().single().longLabel.toString())

            // The lock is set while the titled shortcut is there: it is relabelled.
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(true); ReadAloudContinueShortcuts.titlesChanged(context)
            waitFor { dynamic().single().longLabel.toString() == "読み上げの続き" }
            assertEquals(url, dynamic().single().intent.dataString)

            // And a shortcut made while it is on has none either.
            val other = url.replace("123", "456")
            onMain { registration!!.unregister(); registration = null }
            val next = state.copy(title = "もう一つのスレ", threadUrl = other)
            onMain { registration = ReadAloudMediaControl.register(next, handlers) }
            onMain { registration!!.publish(next.copy(isPlaying = false)) }
            waitFor { dynamic().singleOrNull()?.intent?.dataString == other }
            assertEquals("読み上げの続き", dynamic().single().longLabel.toString())
        } finally {
            com.valoser.futacha.shared.service.TitlesOutsideTheApp.setLockSet(false); ReadAloudContinueShortcuts.titlesChanged(context)
        }
    }
}
