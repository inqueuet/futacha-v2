package com.valoser.futacha

import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction
import com.valoser.futacha.shared.state.threadHistoryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The continue-reading shortcut as the launcher shows it follows what was asked (titles hidden under the lock, no
 * thread that left every history), pinned shortcuts included, and a change the launcher refused, failed or did not
 * show is tried again until it shows.
 */
class ContinueShortcutOwnerTest {
    private val url = "https://may.2chan.net/b/res/123.htm"
    private val show = ReadAloudContinueShortcutAction.Show(url, "猫スレ", "125")

    /** A launcher with one shortcut id. [refuse] changes answer false; [fail] changes throw; [ignore] changes answer true and change nothing. */
    private class FakeLauncher : ContinueShortcutLauncher {
        var shortcut: ShownContinueShortcut? = null
        var refuse = 0
        var fail = 0
        var ignore = 0
        var failReads = 0
        val changes = mutableListOf<String>()

        private fun change(name: String, effect: () -> Unit): Boolean {
            changes += name
            if (fail > 0) { fail--; throw IllegalStateException("launcher failed") }
            if (refuse > 0) { refuse--; return false }
            if (ignore > 0) { ignore--; return true }
            effect()
            return true
        }

        private fun label(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean) =
            show.title.takeUnless { titleHidden }.orEmpty().ifBlank { CONTINUE_READING_PLAIN_LABEL }

        override fun shown(): ShownContinueShortcut? {
            if (failReads > 0) { failReads--; throw IllegalStateException("read failed") }
            return shortcut
        }
        override fun push(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean) = change("push") {
            shortcut = ShownContinueShortcut(
                show.threadUrl, show.postId, label(show, titleHidden), dynamic = true, pinned = shortcut?.pinned == true, inHistory = inHistory
            )
        }
        override fun update(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean) = change("update") {
            shortcut = shortcut?.copy(threadUrl = show.threadUrl, postId = show.postId, longLabel = label(show, titleHidden), inHistory = inHistory)
        }
        override fun updateToNoThread() = change("updateToNoThread") {
            shortcut = shortcut?.copy(threadUrl = null, postId = null, longLabel = CONTINUE_READING_PLAIN_LABEL, inHistory = false)
        }
        override fun removeDynamic() = change("removeDynamic") {
            shortcut = shortcut?.takeIf { it.pinned }?.copy(dynamic = false)
        }
        /** The person pins the shortcut on the home screen. */
        fun pin() { shortcut = shortcut!!.copy(pinned = true) }
    }

    private val launcher = FakeLauncher()
    private val retries = ArrayDeque<Pair<Long, () -> Unit>>()
    /** Whether titles are hidden outside the app, as the owner reads it (TitlesOutsideTheApp in the app). */
    private var hidden = false
    private val owner = ContinueShortcutOwner(launcher, later = { delay, retry -> retries.addLast(delay to retry) }, titleHidden = { hidden }).apply {
        // The thread is in a history from the start, as a thread opened from a board is.
        historyNow(setOf(threadHistoryKey(url)!!))
    }

    private fun runRetries(max: Int = 20): List<Long> {
        val delays = mutableListOf<Long>()
        repeat(max) {
            val (delay, retry) = retries.removeFirstOrNull() ?: return delays
            delays += delay
            retry()
        }
        return delays
    }

    @Test fun aPinnedShortcutLosesItsThreadWhenTheThreadLeavesEveryHistoryAndItsTitleUnderTheLock() {
        owner.apply(show)
        launcher.pin()
        owner.apply(ReadAloudContinueShortcutAction.Remove)
        assertEquals("猫スレ", launcher.shortcut!!.longLabel)

        run { hidden = true; owner.titlesChanged() }
        assertEquals(CONTINUE_READING_PLAIN_LABEL, launcher.shortcut!!.longLabel)
        assertEquals(url, launcher.shortcut!!.threadUrl)

        owner.historyNow(emptySet())
        val left = launcher.shortcut!!
        assertTrue(left.pinned)
        assertNull(left.threadUrl)
        assertNull(left.postId)
        assertEquals(CONTINUE_READING_PLAIN_LABEL, left.longLabel)
        assertTrue(retries.isEmpty())
    }

    @Test fun aThreadThatLeftEveryHistoryLosesBothItsDynamicAndItsPinnedShortcut() {
        owner.apply(show)
        launcher.pin()
        owner.historyNow(emptySet())
        assertEquals(listOf("push", "removeDynamic", "updateToNoThread"), launcher.changes)
        assertEquals(ShownContinueShortcut(null, null, CONTINUE_READING_PLAIN_LABEL, dynamic = false, pinned = true, inHistory = false), launcher.shortcut)
    }

    @Test fun aHideTheLauncherRefusesFailsOrDoesNotShowIsTriedAgainUntilItShows() {
        for (fault in listOf("refuse", "fail", "ignore", "failRead")) {
            val launcher = FakeLauncher()
            val retries = ArrayDeque<Pair<Long, () -> Unit>>()
            hidden = false
            val owner = ContinueShortcutOwner(launcher, later = { delay, retry -> retries.addLast(delay to retry) }, titleHidden = { hidden })
            owner.historyNow(setOf(threadHistoryKey(url)!!))
            owner.apply(show)
            when (fault) {
                "refuse" -> launcher.refuse = 3
                "fail" -> launcher.fail = 3
                "ignore" -> launcher.ignore = 3
                "failRead" -> launcher.failReads = 3
            }
            run { hidden = true; owner.titlesChanged() }
            assertEquals(fault, "猫スレ", launcher.shortcut!!.longLabel)
            val delays = buildList {
                repeat(10) { val (delay, retry) = retries.removeFirstOrNull() ?: return@repeat; add(delay); retry() }
            }
            assertEquals(fault, CONTINUE_READING_PLAIN_LABEL, launcher.shortcut!!.longLabel)
            assertEquals(fault, "125", launcher.shortcut!!.postId)
            assertEquals(fault, listOf(1_000L, 2_000L, 4_000L), delays)
            assertTrue(fault, retries.isEmpty())
        }
    }

    @Test fun onlyOneRetryWaitsAtATimeAndTheWaitStopsGrowingAtAMinute() {
        owner.apply(show)
        launcher.refuse = Int.MAX_VALUE
        run { hidden = true; owner.titlesChanged() }
        run { hidden = true; owner.titlesChanged() }
        owner.historyNow(setOf(threadHistoryKey(url)!!, "other"))
        assertEquals(1, retries.size)
        val delays = runRetries(10)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L, 60_000L), delays)
        launcher.refuse = 0
        runRetries(1)
        assertEquals(CONTINUE_READING_PLAIN_LABEL, launcher.shortcut!!.longLabel)
        assertTrue(retries.isEmpty())
    }

    @Test fun aShowUnderTheLockHasNoTitleAndAThreadReadAgainMayBeShownAgain() {
        run { hidden = true; owner.titlesChanged() }
        owner.apply(show)
        assertEquals(CONTINUE_READING_PLAIN_LABEL, launcher.shortcut!!.longLabel)
        run { hidden = false; owner.titlesChanged() }
        owner.historyNow(emptySet())
        assertNull(launcher.shortcut)
        // Read again later (so back in a history): shown again, and kept.
        owner.historyNow(setOf(threadHistoryKey(url)!!))
        owner.apply(show)
        assertEquals(url, launcher.shortcut!!.threadUrl)
        assertEquals("猫スレ", launcher.shortcut!!.longLabel)
        assertTrue(retries.isEmpty())
    }

    @Test fun theReaderComparesWithTheDynamicShortcutOnly() {
        owner.apply(show)
        assertEquals(url, owner.shownDynamic()?.threadUrl)
        launcher.pin()
        owner.apply(ReadAloudContinueShortcutAction.Remove)
        assertNull(owner.shownDynamic())
        assertEquals(url, launcher.shortcut!!.threadUrl)
    }
}
