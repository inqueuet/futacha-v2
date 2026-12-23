package com.valoser.futacha

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The saved page viewer made again (rotation, a new renderer): which page it shows, and the lock answers it applies. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SavedHtmlRestoreTest {
    private val opened = Uri.parse("content://com.example.documents/tree/a/document/a%2Fthread.html")

    /** A link followed before is shown again, not the opened document (before, the window went back to A). */
    @Test fun thePageFollowedIsShownAgain() {
        val followed = "content://com.example.documents/tree/a/document/a%2Fother.html"
        assertEquals(Uri.parse(followed), savedHtmlPageToRestore(opened, followed))
    }

    /**
     * Each way the window is made again (the app ended, the renderer lost) × each moment (before the page was drawn, once
     * drawn, scrolled since): the same page, at the same place.
     */
    @Test fun thePageComesBackAtItsPlaceHoweverTheWindowIsMadeAgain() {
        val followed = Uri.parse("content://com.example.documents/tree/a/document/a%2Fother.html")
        for (lost in listOf(false, true)) for (moment in listOf("before it was drawn", "drawn", "scrolled")) {
            val place = SavedHtmlPlace({ 0L }, followed, scroll = 0 to 700, rendererLosses = 0)
            if (moment != "before it was drawn") { place.drawing(followed); assertEquals(0 to 700, place.drawn()) }
            val onScreen = when (moment) { "drawn" -> 0 to 700; "scrolled" -> 0 to 1200; else -> 0 to 0 }
            if (lost) assertEquals(true, place.rendererLost(onScreen))
            // After a loss the view is gone: nothing on screen to read.
            val kept = place.kept { if (lost) null else onScreen }
            assertEquals("$moment, renderer lost: $lost", if (moment == "scrolled") 0 to 1200 else 0 to 700, kept)
            assertEquals(followed, place.shown)
        }
    }

    /** A page that kills its renderer each time is given up; one that stood for a while lost it to the system's memory. */
    @Test fun onlyAPageThatKeepsLosingItsRendererIsGivenUp() {
        var now = 0L
        val place = SavedHtmlPlace({ now }, opened, scroll = null, rendererLosses = 0)
        repeat(5) {
            assertEquals(null, place.drawn())
            now += SavedHtmlPlace.STOOD_MILLIS
            assertEquals("loss $it, after it stood", true, place.rendererLost(0 to 0))
            place.kept { null }.also { place.startOver(opened) }
        }
        now += 10
        assertEquals(false, place.rendererLost(0 to 0))
        val again = SavedHtmlPlace({ now }, opened, scroll = null, rendererLosses = 1)
        assertEquals(false, again.rendererLost(null))
    }

    /** A link followed starts at its top, and a page refused gives its place up with it. */
    @Test fun anotherPageStartsAtItsTop() {
        val followed = Uri.parse("content://com.example.documents/tree/a/document/a%2Fother.html")
        val place = SavedHtmlPlace({ 0L }, opened, scroll = 0 to 700, rendererLosses = 0)
        place.drawing(followed)
        assertEquals(followed, place.shown)
        assertEquals(null, place.drawn())
    }

    /** Only a page of the opened document's provider is taken from the saved state; anything else shows the opened one. */
    @Test fun onlyAPageOfTheSameProviderIsTakenBack() {
        assertEquals(opened, savedHtmlPageToRestore(opened, null))
        assertEquals(opened, savedHtmlPageToRestore(opened, "content://com.example.other/document/x.html"))
        assertEquals(opened, savedHtmlPageToRestore(opened, "file:///sdcard/Download/x.html"))
        assertEquals(opened, savedHtmlPageToRestore(opened, "https://may.2chan.net/b/res/1.htm"))
        val openedFile = Uri.parse("file:///sdcard/a.html")
        assertEquals(openedFile, savedHtmlPageToRestore(openedFile, "file:///sdcard/b.html"))
        val long = "content://com.example.documents/document/" + "a".repeat(MAX_SAVED_HTML_PAGE_URI_CHARS)
        assertEquals(opened, savedHtmlPageToRestore(opened, long))
    }

    /**
     * Protected at once on each ask; an older "no lock" that comes after a newer "lock set" is not applied (before, each
     * answer was applied as it came, the last one winning).
     */
    @Test fun anOlderAnswerNeverUndoesANewerOne() {
        val scope = TestScope(StandardTestDispatcher())
        val answers = ArrayDeque<CompletableDeferred<Boolean>>()
        val applied = mutableListOf<Boolean>()
        val protection = LatestSnapshotProtection(scope, { CompletableDeferred<Boolean>().also { answers += it }.await() }, { applied += it })
        protection.askAgain()
        scope.runCurrent()
        protection.askAgain()
        scope.runCurrent()
        assertEquals("protected while asking", listOf(true, true), applied)
        val (first, second) = answers.toList()
        second.complete(true)
        scope.runCurrent()
        first.complete(false)
        scope.runCurrent()
        assertEquals(listOf(true, true, true), applied)
    }

    /** The newest answer is applied, "no lock" included. */
    @Test fun theNewestAnswerIsApplied() {
        val scope = TestScope(StandardTestDispatcher())
        val applied = mutableListOf<Boolean>()
        LatestSnapshotProtection(scope, { false }, { applied += it }).askAgain()
        scope.runCurrent()
        assertEquals(listOf(true, false), applied)
    }
}
