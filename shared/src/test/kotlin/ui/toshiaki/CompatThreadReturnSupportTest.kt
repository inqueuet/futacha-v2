package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicViewerCaller
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 2026-10-13 全体検証 7.6 の1: coming back from the thread's own child screens is not opening the thread. */
class CompatThreadReturnSupportTest {
    private val thread = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG)
    private val viewer = ClassicHost.Viewer("tab-a", 0, ClassicViewerCaller.THREAD)
    private val gallery = ClassicHost.Gallery("tab-a")

    private fun returns(previous: ClassicHost?, lastTab: String? = "tab-a", tab: String = "tab-a") =
        toshiakiThreadReturnsFromOwnChild(previous, lastTab, tab)

    @Test
    fun childScreensOfTheSameThreadDoNotCountAsOpening() {
        assertTrue(returns(viewer))
        assertTrue(returns(gallery))
        assertTrue(returns(ClassicHost.Viewer("tab-a", 1, ClassicViewerCaller.GALLERY)))
        assertTrue(returns(ClassicHost.Settings(path = "thread", origin = thread)))
        assertTrue(returns(ClassicHost.Settings(path = "viewer", origin = viewer)))
        assertTrue(returns(ClassicHost.Help(thread)))
        assertTrue(returns(ClassicHost.Help(ClassicHost.Settings(origin = thread))))
        assertTrue(returns(ClassicHost.ToolbarEditor(ClassicToolbarSurface.THREAD, thread)))
        assertTrue(returns(ClassicHost.ToolbarEditor(ClassicToolbarSurface.VIEWER, viewer)))
    }

    @Test
    fun openingTheThreadStillCountsAsOpening() {
        // First open, from the catalog, the main screen or a deep link.
        assertFalse(returns(null, lastTab = null))
        assertFalse(returns(ClassicHost.Main))
        assertFalse(returns(ClassicHost.Catalog("board")))
        assertFalse(returns(thread))
        // The post screen keeps its refresh, also through its toolbar editor.
        assertFalse(returns(ClassicHost.Post("tab-a")))
        assertFalse(returns(ClassicHost.ToolbarEditor(ClassicToolbarSurface.POST, ClassicHost.Post("tab-a"))))
        // Settings opened from the catalog or the main screen are not this thread's.
        assertFalse(returns(ClassicHost.Settings(origin = ClassicHost.Catalog("board"))))
        assertFalse(returns(ClassicHost.Help(ClassicHost.Main)))
        assertFalse(returns(ClassicHost.SavedThreads(thread)))
    }

    @Test
    fun anotherThreadIsOpenedAsUsual() {
        // The viewer of another tab, or a deep link opened from the settings of thread A that shows thread B.
        assertFalse(returns(ClassicHost.Viewer("tab-b", 0, ClassicViewerCaller.THREAD)))
        assertFalse(returns(ClassicHost.Gallery("tab-b")))
        assertFalse(returns(ClassicHost.Settings(origin = thread), lastTab = "tab-a", tab = "tab-b"))
        assertFalse(returns(viewer, lastTab = "tab-b"))
    }

    @Test
    fun theTrackerReadsTheLastHostAndTab() {
        val tracker = ToshiakiThreadReturnTracker()
        assertFalse(tracker.returnsFromOwnChild("tab-a"))
        tracker.lastThreadTabKey = "tab-a"
        tracker.lastHost = viewer
        assertTrue(tracker.returnsFromOwnChild("tab-a"))
        tracker.lastHost = ClassicHost.Post("tab-a")
        assertFalse(tracker.returnsFromOwnChild("tab-a"))
    }

    @Test
    fun backFromTheThreadsOwnScreensIsNotRecordedAsAVisit() {
        // audit2 S17A-01: each return re-recorded the history visit and lifted a deletion made meanwhile.
        val tracker = ToshiakiThreadReturnTracker()
        tracker.lastThreadTabKey = "tab-a"
        for (host in listOf(
            viewer,
            gallery,
            ClassicHost.Settings(origin = thread),
            ClassicHost.Post("tab-a"),
            ClassicHost.ToolbarEditor(ClassicToolbarSurface.POST, ClassicHost.Post("tab-a"))
        )) {
            tracker.lastHost = host
            assertTrue(tracker.returnsWithoutOpening("tab-a"), "$host")
        }
        // Opening it is a visit: from the catalog, another tab's post screen, or as another tab.
        tracker.lastHost = ClassicHost.Catalog("board")
        assertFalse(tracker.returnsWithoutOpening("tab-a"))
        tracker.lastHost = ClassicHost.Post("tab-b")
        assertFalse(tracker.returnsWithoutOpening("tab-a"))
        tracker.lastHost = viewer
        assertFalse(tracker.returnsWithoutOpening("tab-b"))
        tracker.lastThreadTabKey = null
        assertFalse(tracker.returnsWithoutOpening("tab-a"))
    }
}
