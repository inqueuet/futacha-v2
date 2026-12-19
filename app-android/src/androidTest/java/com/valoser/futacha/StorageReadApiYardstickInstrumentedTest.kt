package com.valoser.futacha

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-3, storage yardstick 1 (the read API): fixed operations on the compatibility store — the DB that Room
 * will take over — then everything read back through the store's own read API, written to
 * `files/yardstick/read-api.txt`. Run before and after a storage change (and twice on one build), the files must be
 * the same. `tools/dev/yardstick.sh` runs it twice with yardstick 2 (the raw rows) and compares.
 *
 * The store has its own file (`yardstick_compat.db`, made anew each run) and a clock that moves one second per
 * read, so nothing depends on the time of day. The operations cover what the four modes write there: boards added,
 * reordered and deleted; tabs opened, updated, selected and one closed per mode (`closedBy`); history past the
 * 200 limit (trimmed to 190) with deletions; reply and new-thread drafts; a thread snapshot; NG rules added and
 * deleted; mode preferences. It records today's behaviour: nothing is asserted about the content.
 * The file is left on the device for yardstick 2 and removed at the start of the next run.
 */
@RunWith(AndroidJUnit4::class)
class StorageReadApiYardstickInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = T0
    private fun clock(): Long { now += 1_000L; return now }

    @Test fun exportAfterFixedOperations() = runBlocking {
        context.deleteDatabase(DB_NAME)
        val store = AndroidCompatibilityStore(context, databaseName = DB_NAME, currentTimeMillis = ::clock)
        store.initialize()
        try {
            operate(store)
            val export = export(store)
            val out = File(context.filesDir, "yardstick").apply { mkdirs() }.resolve("read-api.txt")
            out.writeText(export)
            val sha = MessageDigest.getInstance("SHA-256").digest(export.toByteArray()).joinToString("") { "%02x".format(it) }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("futacha-yardstick", "read-api lines=${export.lines().size} sha256=$sha")
            })
            assertTrue(export.isNotBlank())
        } finally {
            store.closeForTest()
        }
    }

    private suspend fun operate(store: AndroidCompatibilityStore) {
        // Boards: three added, reordered, one deleted.
        val boards = listOf("may" to "https://may.2chan.net/b/", "img" to "https://img.2chan.net/b/", "dat" to "https://dat.2chan.net/b/")
            .mapIndexed { i, (name, url) -> ClassicBoard(compatBoardKey(url), name, url, url, i) }
        store.upsertBoards(boards)
        store.reorderBoards(boards.reversed().map { it.key })
        store.deleteBoard(boards[2].key)
        val board = boards[0]

        // Tabs: four threads opened with their history, one updated, one selected, a scroll position kept.
        val tabs = (1..4).map { n -> tab(board, 1_000_000_000L + n, "スレ$n") }
        tabs.forEach { store.openTab(it, history(board, it.threadNo, it.title)) }
        store.updateTab(tabs[1].copy(replyCount = 12, checkedReplyCount = 5, contentUpdatedAtEpochMillis = clock()))
        store.selectTab(tabs[2].key)
        store.updateScrollAnchor(tabs[2].key, ScrollAnchor(postNo = tabs[2].threadNo, offsetPx = 120, fallbackIndex = 3))

        // History past the limit: 205 visits (the store trims to 190), then deletions.
        (1..205).forEach { n -> store.recordHistoryVisit(history(board, (2_000_000_000L + n).toString(), "履歴$n")) }
        store.deleteHistory(threadUrl(board, (2_000_000_000L + 205).toString()))
        store.deleteHistories(listOf(204L, 203L).map { threadUrl(board, (2_000_000_000L + it).toString()) })

        // Drafts.
        store.saveDraft(ClassicReplyDraft(tabs[0].key, name = "名前", comment = "下書き本文", deleteKey = "dk", updatedAtEpochMillis = clock()))
        store.saveDraft(ClassicReplyDraft(tabs[3].key, comment = "消す下書き", updatedAtEpochMillis = clock()))
        store.deleteDraft(tabs[3].key)
        store.saveBuildDraft(ClassicBuildDraft(board.key, subject = "題", comment = "スレ立ての下書き", updatedAtEpochMillis = clock()))

        // A thread snapshot (what "保存" and the reading cache keep).
        store.saveThreadSnapshotCountingPosts(ClassicThreadSnapshot(
            tabKey = tabs[0].key, revision = 1, fetchedAtEpochMillis = clock(), boardTitle = "二次元裏",
            posts = listOf(
                ClassicPostSnapshot(position = 0, postNo = tabs[0].threadNo, timestamp = "25/11/08(土)13:42:53", messageHtml = "本文<br>1"),
                ClassicPostSnapshot(position = 1, postNo = "1000000099", timestamp = "25/11/08(土)13:43:10", messageHtml = "&gt;引用")
            )
        ))

        // NG: three kinds added, one deleted.
        store.upsertNgRule(ClassicNgRule("ng-1", ClassicNgKind.CATALOG_WORD, board.key, "あああ", clock()))
        store.upsertNgRule(ClassicNgRule("ng-2", ClassicNgKind.CATALOG_THREAD, board.key, "1000000004", clock(), memo = "メモ"))
        store.upsertNgRule(ClassicNgRule("ng-3", ClassicNgKind.entries.last(), board.key, "い+", clock(), isRegex = true))
        store.deleteNgRule("ng-2")

        // Per mode: a preference and one tab closed by that mode (its undo record), as each mode's screens do.
        val extra = ExperienceProfile.entries.mapIndexed { i, p -> tab(board, 3_000_000_000L + i, "閉じる${p.persistedValue}") }
        extra.forEach { store.openTab(it) }
        ExperienceProfile.entries.zip(extra).forEach { (profile, tab) ->
            store.savePreference("compat.yardstick.${profile.persistedValue}", "値-${profile.persistedValue}")
            store.saveSharedData(mapOf("shared.yardstick.${profile.persistedValue}" to "共有-${profile.persistedValue}"))
            store.closeTabs(setOf(tab.key), clock(), closedBy = profile.persistedValue)
        }
    }

    private suspend fun export(store: AndroidCompatibilityStore): String = buildString {
        fun section(name: String, lines: List<Any?>) {
            append("## ").append(name).append(" (").append(lines.size).append(")\n")
            lines.forEach { append(it).append('\n') }
        }
        section("boards", store.boards.first())
        val tabs = store.tabs.first()
        section("tabs", tabs)
        section("workspace", listOf(store.workspace.first()))
        section("history", store.history.first())
        section("preferences", store.preferences.first().toSortedMap().map { (k, v) -> "$k=$v" })
        section("ngRules", store.ngRules.first())
        section("drafts", tabs.map { it.key to store.loadDraft(it.key) })
        section("buildDrafts", store.boards.first().map { it.key to store.loadBuildDraft(it.key) })
        section("snapshots", tabs.map { it.key to store.loadThreadSnapshot(it.key) })
        val at = now
        section("closedTabBatches", ExperienceProfile.entries.map { p ->
            "${p.persistedValue} count=${store.countClosedTabBatches(p.persistedValue, at)}"
        } + listOf("pending=${store.loadPendingClosedTabs(at)}"))
        section("sharedData", store.loadSharedData().toSortedMap().map { (k, v) -> "$k=$v" })
    }

    private fun threadUrl(board: ClassicBoard, no: String) = "${board.canonicalUrl}res/$no.htm"

    private fun tab(board: ClassicBoard, no: Long, title: String): ClassicTab {
        val url = threadUrl(board, no.toString())
        val t = clock()
        return ClassicTab(compatTabKey(url), url, url, board.key, board.name, no.toString(), title,
            insertedAtEpochMillis = t, contentUpdatedAtEpochMillis = t)
    }

    private fun history(board: ClassicBoard, no: String, title: String): ClassicHistoryEntry {
        val url = threadUrl(board, no)
        return ClassicHistoryEntry(url, url, board.key, board.name, no, title, contentUpdatedAtEpochMillis = clock())
    }

    private companion object {
        const val DB_NAME = "yardstick_compat.db"
        const val T0 = 1_760_000_000_000L
    }
}
