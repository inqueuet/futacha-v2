package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A scroll position is written often (every pause of a scroll). Showing it under the store's lock, in commit order
 * (2026-12-15), patches the shown tab in memory: it adds no statement, and never reads every tab again. Counted with the
 * store's own statements, 20 positions over 30 open tabs; the code before measured the same count.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ScrollWriteCountTest {
    @Test fun scrollPositionsTakeAsManyStatementsAsBeforeAndReadNoTabList() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-scroll-count").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            store.importModernBoards(listOf(BoardSummary("b", "may", "", "https://may.2chan.net/b/", "")))
            val tabs = (1..30).map { n ->
                val url = "https://may.2chan.net/b/res/$n.htm"
                ClassicTab(compatTabKey(url), url, url, compatBoardKey("https://may.2chan.net/b/"), "may", "$n", "スレ$n",
                    insertedAtEpochMillis = n.toLong(), contentUpdatedAtEpochMillis = n.toLong())
            }
            tabs.forEach { store.openTab(it) }
            val statements = mutableListOf<RecordingCompatSql.Statement>()
            store.compatSqlWrapperForTest = { sql -> RecordingCompatSql(sql) { statement -> synchronized(statements) { statements += statement } } }
            repeat(20) { i -> store.updateScrollAnchor(tabs[i % 3].key, ScrollAnchor(postNo = "${100 + i}", offsetPx = i)) }
            val shown = store.tabs.first().first { it.key == tabs[19 % 3].key }
            assertEquals("119", shown.scrollAnchor.postNo, "the last position is shown")
            val tabListReads = statements.count(::readsTheWholeTabList)
            // The check sees the store's whole reads, as they are written (readTabs, readAllTabViews).
            assertTrue(readsTheWholeTabList(RecordingCompatSql.Statement("query", "compat_tab", null)))
            assertTrue(readsTheWholeTabList(RecordingCompatSql.Statement("query", "compat_tab_view", "EXISTS(SELECT 1 FROM compat_tab WHERE x)")))
            println("scroll statements: ${statements.size}, tab list reads: $tabListReads")
            assertEquals(0, tabListReads, "no tab list read again")
            assertTrue(statements.size <= SCROLL_STATEMENTS_BEFORE, "${statements.size} statements, before: $SCROLL_STATEMENTS_BEFORE")
        } finally { root.deleteRecursively() }
    }

    /** The whole tab list: compat_tab read with no selection, or the views of every existing tab. */
    private fun readsTheWholeTabList(it: RecordingCompatSql.Statement) =
        it.method == "query" && it.sql in setOf("compat_tab", "compat_tab_view") && (it.selection == null || it.selection.startsWith("EXISTS("))

    private companion object {
        /** Measured on the code before 2026-12-15 (52357e05) with this test. */
        const val SCROLL_STATEMENTS_BEFORE = 120
    }
}
