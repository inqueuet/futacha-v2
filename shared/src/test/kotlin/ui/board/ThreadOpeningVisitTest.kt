package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiThreadReturnTracker
import com.valoser.futacha.shared.ui.ftutter.FtutterThreadMemory
import kotlin.test.*

class ThreadOpeningVisitTest {
    private fun post(id: String) = Post(id = id, author = null, subject = null, timestamp = "", messageHtml = "本文", imageUrl = null, thumbnailUrl = null)
    private val posts = (1..4).map { post("$it") }

    @Test fun settingsViewerAndWritingReturnsRetainTheConsumedToshiakiOpening() {
        val host = ToshiakiThreadReturnTracker()
        val first = host.openingVisit("a").apply { initialize(2) { "2" } }
        assertEquals(2, first.tracker!!.accept(posts, emptySet())?.newPosts)
        host.lastThreadTabKey = "a"
        listOf<ClassicHost>(ClassicHost.Settings(origin = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG)),
            ClassicHost.Viewer("a", 0, ClassicViewerCaller.THREAD), ClassicHost.Post("a"),
            ClassicHost.ToolbarEditor(ClassicToolbarSurface.POST, ClassicHost.Post("a"))).forEach { child ->
            host.lastHost = child
            val resumed = host.openingVisit("a").apply { initialize(1) { "1" } }
            assertSame(first, resumed)
            assertNull(resumed.tracker!!.accept(posts + post("5"), emptySet()))
        }
        host.lastHost = ClassicHost.Catalog("board")
        val reopened = host.openingVisit("a").apply { initialize(4) { "4" } }
        assertNotSame(first, reopened)
        assertEquals(1, reopened.tracker!!.accept(posts + post("5"), emptySet())?.newPosts)
    }

    @Test fun anotherThreadOpenedFromAChildStartsItsOwnOpening() {
        val host = ToshiakiThreadReturnTracker()
        val first = host.openingVisit("a")
        host.lastThreadTabKey = "a"
        host.lastHost = ClassicHost.Post("a")
        assertNotSame(first, host.openingVisit("b"))
    }

    @Test fun ftutterHeldPagesKeepTheOpeningUntilAnActualOpenStartsAnother() {
        val memory = FtutterThreadMemory()
        memory.open("url", false, 2, "2")
        val first = memory.opening("url")
        memory.put("url", ThreadPage("1", null, null, null, posts))
        assertEquals(2, first.tracker!!.accept(memory.page("url")!!.posts, emptySet())?.newPosts)
        assertSame(first, memory.opening("url"))
        assertNull(memory.opening("url").tracker!!.accept(posts + post("5"), emptySet()))
        memory.open("url", true, 4, "4")
        assertNotSame(first, memory.opening("url"))
        assertEquals(1, memory.opening("url").tracker!!.accept(posts + post("5"), emptySet())?.newPosts)
        assertTrue(memory.takeRefresh("url"))
    }

    /**
     * Where an opening started is read once. ftutter gives the last post from its stored read boundaries (a decode of up
     * to 18,000 characters) and its host calls `initialize` on every recomposition; before, it decoded them each time
     * only for the value to be ignored. The last post is a function the first call alone runs.
     */
    @Test fun theStartIsReadOnlyByTheFirstInitialize() {
        val visit = com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit()
        var reads = 0
        repeat(50) { round -> visit.initialize(10 + round) { reads++; "100$round" } }
        assertEquals(1, reads)
        val first = visit.tracker
        visit.initialize(99) { reads++; "other" }
        assertSame(first, visit.tracker)
        assertEquals(1, reads)
    }
}
