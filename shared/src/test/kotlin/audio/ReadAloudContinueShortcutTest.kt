package com.valoser.futacha.shared.audio

import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction.None
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction.Remove
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction.Show
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReadAloudContinueShortcutTest {
    private val url = "https://may.2chan.net/b/res/123.htm"
    private fun reading(index: Int, playing: Boolean = true, total: Int = 10, threadUrl: String? = url) =
        ReadAloudMediaControl.State("スレ", "may/b", isPlaying = playing, index = index, total = total, threadUrl = threadUrl)

    @Test fun theThreadUrlComesFromTheBoardAndNumber() {
        assertEquals(url, readAloudThreadUrl("https://may.2chan.net/b/futaba.php", "123"))
        assertNull(readAloudThreadUrl("https://example.com/tutorial/futaba.php", "123"))
        assertNull(readAloudThreadUrl("https://may.2chan.net/b/futaba.php", ""))
        assertNull(readAloudThreadUrl(null, "123"))
    }

    /** The tracker with a launcher: what it says to show or remove is what [installed] holds afterwards. */
    private class Launcher(var installed: String? = null, var installedPostId: String? = null) {
        val tracker = ReadAloudContinueShortcutTracker()
        fun onChange(state: ReadAloudMediaControl.State?): ReadAloudContinueShortcutAction =
            tracker.onChange(state, installed, installedPostId).also { action ->
                when (action) {
                    is Show -> { installed = action.threadUrl; installedPostId = action.postId }
                    Remove -> { installed = null; installedPostId = null }
                    None -> Unit
                }
            }
    }

    @Test fun pausingShowsTheShortcutOnceAndReadingOnChangesNothing() {
        val launcher = Launcher()
        assertEquals(None, launcher.onChange(reading(0)))
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(3, playing = false)))
        assertEquals(None, launcher.onChange(reading(3)))
        assertEquals(None, launcher.onChange(reading(4, playing = false)))
    }

    @Test fun leavingPartWayShowsItAndLeavingAtTheEndRemovesIt() {
        val launcher = Launcher()
        launcher.onChange(reading(2))
        assertEquals(Show(url, "スレ"), launcher.onChange(null))

        launcher.onChange(reading(9))
        assertEquals(Remove, launcher.onChange(null))
        // Nothing left to remove after that.
        launcher.onChange(reading(9))
        assertEquals(None, launcher.onChange(null))
    }

    @Test fun anIdleScreenOrAReaderWithoutAThreadLeavesNoShortcut() {
        val launcher = Launcher()
        assertEquals(None, launcher.onChange(ReadAloudMediaControl.State("スレ", idle = true, threadUrl = url)))
        assertEquals(None, launcher.onChange(reading(2, playing = false, threadUrl = null)))
        assertEquals(None, launcher.onChange(null))
    }

    // Phase 11 audit: the three ways the remembered "shown" URL went wrong.
    @Test fun finishingAnotherThreadLeavesTheShortcutOfTheOneThatWasPaused() {
        val other = "https://may.2chan.net/b/res/999.htm"
        val launcher = Launcher()
        launcher.onChange(reading(3, playing = false))
        launcher.onChange(null)
        assertEquals(url, launcher.installed)

        launcher.onChange(reading(9, threadUrl = other))
        assertEquals(None, launcher.onChange(null))
        assertEquals(url, launcher.installed)
    }

    @Test fun aShortcutFromBeforeARestartIsRemovedWhenItsThreadIsReadToTheEnd() {
        // A new process: the tracker is new, the launcher still has the shortcut.
        val launcher = Launcher(installed = url)
        launcher.onChange(reading(9))
        assertEquals(Remove, launcher.onChange(null))
    }

    @Test fun aShortcutTheSystemDroppedIsShownAgainForTheSameThread() {
        val launcher = Launcher()
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(3, playing = false)))
        launcher.installed = null
        launcher.onChange(reading(3))
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(4, playing = false)))
    }

    // 12-8: the ふたちゃ mode's reader says which post it is at; the shortcut carries it and follows it.
    @Test fun theShortcutCarriesThePostAndFollowsTheReaderInTheSameThread() {
        val launcher = Launcher()
        assertEquals(Show(url, "スレ", "456"), launcher.onChange(reading(3, playing = false).copy(postId = "456")))
        assertEquals(None, launcher.onChange(reading(3, playing = false).copy(postId = "456")))
        launcher.onChange(reading(4).copy(postId = "457"))
        assertEquals(Show(url, "スレ", "458"), launcher.onChange(reading(5, playing = false).copy(postId = "458")))
        // Leaving part way keeps the last post.
        launcher.onChange(reading(6).copy(postId = "459"))
        assertEquals(Show(url, "スレ", "459"), launcher.onChange(null))
        assertEquals("459", launcher.installedPostId)
    }

    @Test fun aFrozenModeReaderReplacesAShortcutWithAPostByOneWithout() {
        // A frozen mode sets no post: its shortcut opens the thread as before.
        val launcher = Launcher(installed = url, installedPostId = "456")
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(3, playing = false)))
        assertEquals(null, launcher.installedPostId)
    }

    @Test fun onlyAPlainPostIdIsCarried() {
        assertEquals("456", readAloudContinuePostIdOrNull("456"))
        assertEquals("01a1ab6e-57e8_755b", readAloudContinuePostIdOrNull("01a1ab6e-57e8_755b"))
        assertNull(readAloudContinuePostIdOrNull(null))
        assertNull(readAloudContinuePostIdOrNull(""))
        assertNull(readAloudContinuePostIdOrNull("4 5"))
        assertNull(readAloudContinuePostIdOrNull("４５６"))
        assertNull(readAloudContinuePostIdOrNull("../456"))
        assertNull(readAloudContinuePostIdOrNull("1".repeat(65)))
        val launcher = Launcher()
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(3, playing = false).copy(postId = "a b")))
    }

    private val key = requireNotNull(com.valoser.futacha.shared.state.threadHistoryKey(url))
    private val other = "https://may.2chan.net/b/res/456.htm"

    // P12-18: the thread being read left every history (deleted, or 全消去): stopping or leaving brought it back.
    @Test fun aThreadDeletedFromTheHistoryWhileReadIsNotShownWhenTheReaderStops() {
        val launcher = Launcher()
        assertEquals(None, launcher.onChange(reading(3)))
        launcher.tracker.forget(setOf(key))
        assertEquals(None, launcher.onChange(reading(4)), "reading on")
        assertEquals(None, launcher.onChange(reading(4, playing = false)), "a pause in the same session")
        assertEquals(None, launcher.onChange(null), "stopped or left")
        assertNull(launcher.installed)
    }

    @Test fun aThreadDeletedWhilePausedIsNotShownAgainOnLeaving() {
        val launcher = Launcher()
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(3, playing = false)))
        launcher.installed = null // removeIfLeft took the shortcut off
        launcher.tracker.forget(setOf(key))
        assertEquals(None, launcher.onChange(null))
        assertNull(launcher.installed)
    }

    @Test fun forgettingOtherThreadsKeepsTheReaderAndANewSessionShowsAgain() {
        val launcher = Launcher()
        launcher.onChange(reading(3))
        launcher.tracker.forget(setOf(requireNotNull(com.valoser.futacha.shared.state.threadHistoryKey(other))))
        assertEquals(Show(url, "スレ"), launcher.onChange(null), "another thread left: this one is kept")
        launcher.installed = null
        launcher.onChange(reading(3))
        launcher.tracker.forget(setOf(key))
        assertEquals(None, launcher.onChange(null))
        // Read again later (a new session): shown as before.
        assertEquals(None, launcher.onChange(reading(5)))
        assertEquals(Show(url, "スレ"), launcher.onChange(reading(5, playing = false)))
        // Another thread after a forgotten one is followed normally.
        launcher.onChange(reading(1, threadUrl = other))
        launcher.tracker.forget(setOf(key))
        assertEquals(Show(other, "スレ"), launcher.onChange(reading(1, playing = false, threadUrl = other)))
    }
}
