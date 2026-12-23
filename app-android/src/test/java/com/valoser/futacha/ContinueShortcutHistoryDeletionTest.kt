package com.valoser.futacha

import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction
import com.valoser.futacha.shared.state.threadHistoryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * What the continue-reading shortcut promises when threads leave the histories: once the launcher took it, no
 * shortcut opens a thread that was in a history and is in none now, and none keeps its title; a thread that was never
 * in a history (a saved thread read aloud) keeps its shortcut. Before, the threads that left were cut to the newest 256
 * before the launcher was asked, so a deletion of 257 or more could keep the shortcut's thread, and what had to go was
 * kept in memory only, so a process gone before the launcher took it kept the shortcut for good.
 */
class ContinueShortcutHistoryDeletionTest {
    private fun thread(n: Int) = "https://may.2chan.net/b/res/${1_000_000 + n}.htm"
    private fun key(n: Int) = threadHistoryKey(thread(n))!!

    /** A launcher with one shortcut id; [failReads] reads throw first. */
    private class Launcher : ContinueShortcutLauncher {
        var shortcut: ShownContinueShortcut? = null
        var failReads = 0
        override fun shown(): ShownContinueShortcut? {
            if (failReads > 0) { failReads--; throw IllegalStateException("read failed") }
            return shortcut
        }
        override fun push(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean {
            shortcut = ShownContinueShortcut(show.threadUrl, show.postId, show.title.ifBlank { CONTINUE_READING_PLAIN_LABEL },
                dynamic = true, pinned = shortcut?.pinned == true, inHistory = inHistory)
            return true
        }
        override fun update(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean {
            shortcut = shortcut?.copy(threadUrl = show.threadUrl, postId = show.postId,
                longLabel = show.title.ifBlank { CONTINUE_READING_PLAIN_LABEL }, inHistory = inHistory)
            return true
        }
        override fun updateToNoThread(): Boolean {
            shortcut = shortcut?.copy(threadUrl = null, postId = null, longLabel = CONTINUE_READING_PLAIN_LABEL, inHistory = false)
            return true
        }
        override fun removeDynamic(): Boolean {
            shortcut = shortcut?.takeIf { it.pinned }?.copy(dynamic = false)
            return true
        }
    }

    private class Owner(val launcher: Launcher = Launcher()) {
        val retries = ArrayDeque<() -> Unit>()
        val owner = ContinueShortcutOwner(launcher, later = { _, retry -> retries.addLast(retry) }, titleHidden = { false })
        fun runRetries() { repeat(10) { (retries.removeFirstOrNull() ?: return)() } }
    }

    private enum class Kind { DYNAMIC, PINNED, BOTH }

    private fun assertNoThread(case: String, launcher: Launcher) {
        val shown = launcher.shortcut ?: return
        assertNull(case, shown.threadUrl)
        assertEquals(case, CONTINUE_READING_PLAIN_LABEL, shown.longLabel)
    }

    @Test fun aDeletionOfAnySizeTakesTheShortcutsThreadWhereverItStands() {
        val sizes = listOf(1, 2, 255, 256, 257, 258, 500, 10_000)
        var cases = 0
        for (size in sizes) for (at in setOf(0, size / 2, size - 1)) for (kind in Kind.entries) for (failFirstRead in listOf(false, true)) {
            val case = "size=$size at=$at kind=$kind failFirstRead=$failFirstRead"
            val history = (0 until size).map(::key).toSet() + key(-1)
            val o = Owner()
            o.owner.historyNow(history)
            o.owner.apply(ReadAloudContinueShortcutAction.Show(thread(at), "猫スレ", "5"))
            when (kind) {
                Kind.DYNAMIC -> Unit
                Kind.PINNED -> o.launcher.shortcut = o.launcher.shortcut!!.copy(dynamic = false, pinned = true)
                Kind.BOTH -> o.launcher.shortcut = o.launcher.shortcut!!.copy(pinned = true)
            }
            assertTrue(case, o.launcher.shortcut!!.inHistory)
            if (failFirstRead) o.launcher.failReads = 1
            // The deletion: every thread but one left (the one kept is not the shortcut's).
            o.owner.historyNow(setOf(key(-1)))
            o.runRetries()
            assertNoThread(case, o.launcher)
            if (kind != Kind.DYNAMIC) assertTrue(case, o.launcher.shortcut!!.pinned)
            cases++
        }
        assertEquals(sizes.sumOf { setOf(0, it / 2, it - 1).size } * Kind.entries.size * 2, cases)
    }

    @Test fun aThreadStillInAnotherHistoryAndAThreadNeverInOneKeepTheirShortcut() {
        val o = Owner()
        o.owner.historyNow(setOf(key(1), key(2)))
        o.owner.apply(ReadAloudContinueShortcutAction.Show(thread(1), "猫スレ", "5"))
        o.owner.historyNow(setOf(key(1)))
        assertEquals(thread(1), o.launcher.shortcut!!.threadUrl)
        assertEquals("猫スレ", o.launcher.shortcut!!.longLabel)

        // A saved thread read aloud: never in a history, so every change of the histories keeps it.
        val saved = Owner()
        saved.owner.historyNow(setOf(key(1)))
        saved.owner.apply(ReadAloudContinueShortcutAction.Show(thread(9), "保存したスレ", "5"))
        for (now in listOf(emptySet(), setOf(key(2)), (0 until 300).map(::key).toSet())) saved.owner.historyNow(now)
        assertEquals(thread(9), saved.launcher.shortcut!!.threadUrl)
        assertEquals("保存したスレ", saved.launcher.shortcut!!.longLabel)
    }

    /** The process is gone between the deletion and the launcher taking it: the next start takes the thread off. */
    @Test fun theNextStartTakesOffAThreadThatLeftWhileTheProcessWasGone() {
        val launcher = Launcher()
        Owner(launcher).apply {
            owner.historyNow(setOf(key(1), key(2)))
            owner.apply(ReadAloudContinueShortcutAction.Show(thread(1), "猫スレ", "5"))
        }
        launcher.shortcut = launcher.shortcut!!.copy(pinned = true)
        // The deletion was saved, and the process died before the owner heard of it.
        val next = Owner(launcher)
        next.owner.historyNow(setOf(key(2)))
        assertNoThread("after a restart", launcher)
    }

    /** Shown before the histories were read (or by an older version, which had no mark): marked once it is seen in one. */
    @Test fun aShortcutShownBeforeTheHistoriesWereReadIsMarkedOnceItsThreadIsSeenInOne() {
        val o = Owner()
        o.owner.apply(ReadAloudContinueShortcutAction.Show(thread(1), "猫スレ", "5"))
        assertEquals(false, o.launcher.shortcut!!.inHistory)
        o.owner.historyNow(setOf(key(1)))
        assertTrue(o.launcher.shortcut!!.inHistory)
        assertEquals("猫スレ", o.launcher.shortcut!!.longLabel)
        assertEquals("5", o.launcher.shortcut!!.postId)
        // Then restarted, and the thread deleted.
        val next = Owner(o.launcher)
        next.owner.historyNow(emptySet())
        assertNoThread("marked, then deleted after a restart", o.launcher)
    }

    /**
     * Seeded orders of shows, deletions, additions, pins and restarts. A model keeps which thread was shown last and
     * whether it has been seen in a history since; after each step, a shortcut that opens a thread seen in a history
     * opens one still in a history.
     */
    @Test fun randomOrdersOfReadingDeletingAndRestartingKeepThePromise() {
        val random = Random(20261217)
        var checked = 0
        repeat(300) { round ->
            val launcher = Launcher()
            var o = Owner(launcher)
            val history = (0 until 20).map(::key).toMutableSet()
            o.owner.historyNow(history.toSet())
            var shownKey: String? = null
            var seen = false
            repeat(30) { step ->
                when (random.nextInt(5)) {
                    0 -> {
                        val n = random.nextInt(30)
                        o.owner.apply(ReadAloudContinueShortcutAction.Show(thread(n), "スレ$n", "1"))
                        shownKey = key(n)
                        seen = key(n) in history
                    }
                    1 -> { history.removeAll(history.shuffled(random).take(random.nextInt(1, 6)).toSet()); o.owner.historyNow(history.toSet()) }
                    2 -> { history += key(random.nextInt(30)); o.owner.historyNow(history.toSet()) }
                    3 -> launcher.shortcut = launcher.shortcut?.copy(pinned = true)
                    else -> { o = Owner(launcher); o.owner.historyNow(history.toSet()) }
                }
                o.runRetries()
                if (shownKey in history) seen = true
                val shown = launcher.shortcut?.threadUrl?.let(::threadHistoryKey)
                if (shown == null) { shownKey = null; seen = false; return@repeat }
                assertEquals("round=$round step=$step", shownKey, shown)
                if (seen) { assertTrue("round=$round step=$step: $shown left every history", shown in history); checked++ }
            }
        }
        assertTrue("the promise was checked $checked times", checked > 1_000)
    }
}
