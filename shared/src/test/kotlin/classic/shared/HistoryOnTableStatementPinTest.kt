package com.valoser.futacha.shared.classic.shared

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql
import com.valoser.futacha.shared.classic.ClassicCatalogReplyCountUpdate
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.registerTestBoard
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 8-8): the statements of としあき(仮)'s history on history_entry's rows. The
 * statement log (:shared:compatSqlLogCheck) keeps today's route, so the rows' statements are pinned here instead:
 * each history function of the compatibility store is called once, in a fixed order, on a store taken as imported,
 * and the ClassicSql calls it makes are compared with quality/compat-sql-log/history-on-table.tsv (step, statement).
 *
 * After a deliberate change, write the pin again with
 * `tools/dev/g.sh :shared:testDebugUnitTest --tests '*HistoryOnTableStatementPinTest' -Pfutacha.recordHistoryOnTable=true`
 * and give the reason in the commit.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class HistoryOnTableStatementPinTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = 1_700_000_000_000L
    private val pin = File("../quality/compat-sql-log/history-on-table.tsv")

    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"

    private fun entry(no: Int, board: String = "b1", title: String = "題$no", anchor: ScrollAnchor = ScrollAnchor()) = ClassicHistoryEntry(
        canonicalUrl = url(no), originalUrl = url(no), boardKey = board, boardName = "板", threadNo = no.toString(), title = title,
        replyCount = no, contentUpdatedAtEpochMillis = now - no, scrollAnchor = anchor, lastVisitedEpochMillis = now - 10 * no,
    )

    private fun normalize(text: String, root: File): String =
        text.replace(root.absolutePath, "<root>").replace(root.canonicalPath, "<root>")
            .replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

    @Test fun theRowsStatementsAreThePinnedOnes() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-s7-pin").toFile()
        val name = "history-on-table-pin.db"
        context.deleteDatabase(name)
        val store = AndroidCompatibilityStore(context, JvmFileSystem(root), name, currentTimeMillis = { now })
        store.takeHistoryAsOnTableForTest()
        val lines = mutableListOf<String>()
        var step: String? = null
        store.compatSqlWrapperForTest = { sql ->
            RecordingCompatSql(sql) { statement -> step?.let { current -> synchronized(lines) { lines += "$current\t${normalize(statement.toString(), root)}" } } }
        }
        suspend fun record(label: String, block: suspend (AndroidCompatibilityStore) -> Unit) {
            step = label
            try { block(store) } finally { step = null }
        }
        try {
            store.initialize()
            listOf("b1", "b2").forEach { store.registerTestBoard(it) }
            record("upsertHistory") { it.upsertHistory(entry(1)) }
            record("upsertHistory again") { it.upsertHistory(entry(1, title = "新しい題", anchor = ScrollAnchor("p3", 2, 1, 1L))) }
            record("recordHistoryVisit") { it.recordHistoryVisit(entry(2, board = "b2")) }
            record("updateHistoryIfPresent") { it.updateHistoryIfPresent(url(2)) { e -> e.copy(replyCount = 40) } }
            record("updateHistoryIfPresent absent") { it.updateHistoryIfPresent(url(9)) { e -> e.copy(replyCount = 40) } }
            record("openTab with history") {
                it.openTab(ClassicTab(compatTabKey(url(3)), url(3), url(3), "b1", "板", "3", "スレ3", insertedAtEpochMillis = now, contentUpdatedAtEpochMillis = now), entry(3))
            }
            record("applyCatalogReplyCounts") { it.applyCatalogReplyCounts(listOf(ClassicCatalogReplyCountUpdate(compatTabKey(url(3)), url(3), 50))) }
            record("read") { it.history.first() }
            record("deleteHistory") { it.deleteHistory(url(1)) }
            record("upsertHistory deleted") { it.upsertHistory(entry(1)) }
            record("forgetHistoryTombstones") { it.forgetHistoryTombstones(listOf(url(1))) }
            record("deleteHistories") { it.deleteHistories(listOf(url(2), url(3))) }
            record("importModernHistory") {
                it.importModernHistory(listOf(ThreadHistoryEntry("4", "b", "題4", "", "may", "https://may.2chan.net/b/futaba.php", lastVisitedEpochMillis = now - 5, replyCount = 7)))
            }
            (10 until 210).forEach { no -> store.upsertHistory(entry(no, board = if (no % 2 == 0) "b1" else "b2")) }
            record("upsertHistory past the limit") { it.upsertHistory(entry(210)) }
            record("deleteBoard") { it.deleteBoard("b2") }
            record("clearHistory") { it.clearHistory() }
        } finally {
            store.closeForTest()
            root.deleteRecursively()
        }

        val header = listOf(
            "# 12-S7 (docs/archive/v2-phase13-design-12-S7.md 8-8): the ClassicSql calls of としあき(仮)'s history on history_entry's rows,",
            "# one history function after another (HistoryOnTableStatementPinTest). Step, statement. Written with",
            "# -Pfutacha.recordHistoryOnTable=true; a change needs its reason in the commit.",
        )
        if (System.getProperty("futacha.recordHistoryOnTable") == "true") {
            pin.writeText((header + lines).joinToString("\n", postfix = "\n"))
            return@runBlocking
        }
        assertTrue(pin.isFile, "No pin $pin: write it with -Pfutacha.recordHistoryOnTable=true")
        val pinned = pin.readLines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue(lines.isNotEmpty(), "the steps made statements")
        assertEquals(pinned.joinToString("\n"), lines.joinToString("\n"), "the rows' statements differ from $pin")
    }
}
