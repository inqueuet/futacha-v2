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
