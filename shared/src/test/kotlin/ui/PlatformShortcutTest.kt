package com.valoser.futacha.shared.ui

import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlatformShortcutTest {
    @Test
    fun knownShortcutLinksAreRecognized() {
        assertEquals(PlatformShortcut.NEW, PlatformShortcut.parse("futacha://shortcut/new"))
        assertEquals(PlatformShortcut.SAVED, PlatformShortcut.parse("futacha://shortcut/saved"))
        assertEquals(PlatformShortcut.SAVED, PlatformShortcut.parse("futacha://shortcut/saved/"))
    }

    @Test
    fun malformedOrUnknownLinksAreIgnored() {
        listOf(
            null,
            "",
            "futacha://shortcut",
            "futacha://shortcut/",
            "futacha://shortcut/readaloud",
            "futacha://shortcut/new?x=1",
            "futacha://shortcut/new#a",
            "futacha://shortcut/new/extra",
            "futacha://SHORTCUT/new",
            "futacha://ai/new",
            "https://shortcut/new",
            "futacha://shortcut/" + "s".repeat(80)
        ).forEach { assertNull(PlatformShortcut.parse(it), "$it") }
    }

    @Test
    fun futachaModeOpensTheRootOrTheSavedList() {
        val saved = futachaNavigationForShortcut(PlatformShortcut.SAVED)
        assertTrue(saved.isSavedThreadsVisible)
        assertNull(saved.selectedBoardId)
        assertNull(saved.selectedThreadId)
        val new = futachaNavigationForShortcut(PlatformShortcut.NEW)
        assertFalse(new.isSavedThreadsVisible)
        assertEquals(FutachaNavigationState(), new)
    }

    // NAV-06: a shortcut tapped while a reply is being sent waits for it, as a link does, and closes the AI settings.
    @Test
    fun aShortcutWaitsForTheSendAndClosesTheAiSettings() = kotlinx.coroutines.runBlocking {
        val tracker = PostingInFlight()
        tracker.begin()
        var settingsClosed = false
        var opened: FutachaNavigationState? = null
        val opening = launch {
            openFutachaShortcut(PlatformShortcut.SAVED, tracker, { settingsClosed = true }) { opened = it }
        }
        repeat(5) { kotlinx.coroutines.yield() }
        assertNull(opened, "must not leave the screen while the reply is being sent")
        assertFalse(settingsClosed)
        tracker.end()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        kotlinx.coroutines.withTimeout(1_000) { opening.join() }
        assertTrue(settingsClosed, "the AI settings must not cover the opened screen")
        assertEquals(futachaNavigationForShortcut(PlatformShortcut.SAVED), opened)
    }
}
