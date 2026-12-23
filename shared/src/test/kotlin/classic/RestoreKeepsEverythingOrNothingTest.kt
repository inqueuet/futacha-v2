package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A restore keeps everything the file holds or nothing of it, and what it says it restored is what it wrote. The tab
 * trim keeps every row within the rows read back. A clear of all history keeps its own mark, so a write of a visit
 * from before it never makes a row again, however many rows the clear marked.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class RestoreKeepsEverythingOrNothingTest {
    private val boardUrl = "https://may.2chan.net/b/"
    private val boardKey = compatBoardKey(boardUrl)
    private val board = ClassicBoard(boardKey, "虹裏", boardUrl, boardUrl, 0)
    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun tab(no: Int, favorite: Boolean = false) = ClassicTab(
        compatTabKey(url(no)), url(no), url(no), boardKey, "虹裏", no.toString(), "題$no",
        insertedAtEpochMillis = no.toLong(), contentUpdatedAtEpochMillis = no.toLong(), favorite = favorite
    )
    private fun row(no: Int, visited: Long) = ClassicHistoryEntry(
        url(no), url(no), boardKey, "虹裏", "$no", "スレ$no", contentUpdatedAtEpochMillis = visited, lastVisitedEpochMillis = visited
    )

    private fun withStore(block: suspend (store: AndroidCompatibilityStore, clock: LongArray) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("restore-whole").toFile()
        val clock = longArrayOf(1_000L)
        val store = androidCompatibilityStore(JvmFileSystem(directory)) { clock[0] }
        try {
            store.initialize()
            store.upsertBoard(board)
            block(store, clock)
        } finally { store.close(); directory.deleteRecursively() }
    }

    private fun backup(tabs: List<ClassicTab> = emptyList(), history: List<ClassicHistoryEntry> = emptyList(),
                       toolbars: List<ClassicToolbarBackup> = emptyList()) =
        encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1, boards = listOf(board), tabs = tabs,
            history = history, toolbars = toolbars))

    @Test fun aRestoreThatWouldCloseTabsIsRefusedWholeAndChangesNothing() = withStore { store, _ ->
        // The file holds 1,000 tabs: more than the highest limit keeps, so some would close at once.
        store.openTab(tab(1))
        val tabsBefore = store.tabs.first().map { it.key }.toSet()
        val historyBefore = store.history.first()
        val limitBefore = store.preferences.first()[CLASSIC_SHARED_TAB_LIMIT_KEY]

        val refused = assertFailsWith<ClassicRestoreRefusedException> {
            store.importSettingsBackup(backup(tabs = (1_001..2_000).map(::tab), history = listOf(row(1_001, 50))),
                restoreUserSettings = true, restoreNgRules = false)
        }

        assertTrue("閉じる" in refused.message.orEmpty(), refused.message)
        assertEquals(tabsBefore, store.tabs.first().map { it.key }.toSet(), "no tab was closed and none restored")
        assertEquals(historyBefore, store.history.first(), "nothing of the file went in")
        assertEquals(limitBefore, store.preferences.first()[CLASSIC_SHARED_TAB_LIMIT_KEY], "nor the raised limit")
    }

    @Test fun aRestoreThatFitsKeepsEveryTabRaisingTheLimitAsBefore() = withStore { store, _ ->
        store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, "$CLASSIC_SHARED_TAB_LIMIT_MIN")
        (1..15).forEach { store.openTab(tab(it)) }

        val report = store.importSettingsBackup(backup(tabs = (101..115).map(::tab)), restoreUserSettings = true, restoreNgRules = false)

        assertEquals(15, report.tabsImported)
        assertEquals(((1..15) + (101..115)).map { compatTabKey(url(it)) }.toSet(), store.tabs.first().map { it.key }.toSet())
    }

    @Test fun theTrimKeepsEveryRowWithinTheRowsReadBackFavouritesCounted() {
        val tabs = (1..600).map { tab(it, favorite = true) } + (601..1_001).map { tab(it) }
        val removed = planSharedTabTrim(tabs, emptySet(), limit = CLASSIC_SHARED_TAB_LIMIT_MAX)
        assertEquals(setOf(compatTabKey(url(601))), removed, "the oldest tab without ★ goes, so the 1,000 rows read hold every ★")
        assertEquals(emptySet(), planSharedTabTrim(tabs.dropLast(1), emptySet(), limit = CLASSIC_SHARED_TAB_LIMIT_MAX))
    }

    @Test fun aClearOfAllHistoryKeepsItsMarkSoAnEarlierVisitMakesNoRowAgain() = withStore { store, clock ->
        store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, "$CLASSIC_SHARED_TAB_LIMIT_MAX")
        // 900 open tabs and 200 rows: more marks than are kept, all of the same time.
        store.importSettingsBackup(
            backup(tabs = (10_000 until 10_900).map(::tab), history = (20_000 until 20_200).map { row(it, 500) }),
            restoreUserSettings = true, restoreNgRules = false
        )
        clock[0] = 2_000
        store.clearHistory()
        clock[0] = 3_000

        // A load of an open tab, asked for before the clear, writes its row now.
        store.upsertHistory(row(10_000, visited = 1_500))
        store.upsertHistory(row(20_000, visited = 1_500))
        assertEquals(emptyList(), store.history.first().map { it.threadNo }, "the clear stays: no row of a visit before it")

        store.upsertHistory(row(10_001, visited = 2_500))
        assertEquals(listOf("10001"), store.history.first().map { it.threadNo }, "a visit after the clear is history again")
    }

    private fun rules(prefix: String, count: Int, createdAt: Long) = List(count) {
        ClassicNgRule("$prefix-$it", ClassicNgKind.CATALOG_WORD, boardKey, "$prefix$it", createdAt + it)
    }

    private suspend fun AndroidCompatibilityStore.restoreRules(rules: List<ClassicNgRule>) = importSettingsBackup(
        encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1, ngRules = rules, workspace = null)),
        restoreUserSettings = false, restoreNgRules = true
    )

    @Test fun ngRulesThatWouldPassTheLimitRefuseTheWholeRestoreWhicheverSideIsOlder() {
        // The rules of the file older than the device's (the file's were lost), and newer (the device's were lost).
        for ((held, brought) in listOf(1_000_000L to 1L, 1L to 1_000_000L)) for (over in listOf(-1, 0, 1)) withStore { store, _ ->
            val own = rules("own", MAX_COMPAT_NG_RULES - 5, held)
            assertEquals(own.size, store.restoreRules(own).ngRulesImported)
            val file = rules("file", 5 + over, brought)
            if (over > 0) {
                val refused = assertFailsWith<ClassicRestoreRefusedException> { store.restoreRules(file) }
                assertTrue("上限" in refused.message.orEmpty(), refused.message)
                assertEquals(own.map { it.id }.toSet(), store.ngRules.first().map { it.id }.toSet(), "nothing changed")
            } else {
                val report = store.restoreRules(file)
                assertEquals(file.size, report.ngRulesImported)
                assertEquals(null, report.leftOut.told())
                assertEquals((own + file).map { it.id }.toSet(), store.ngRules.first().map { it.id }.toSet())
            }
        }
    }

    @Test fun whatARestoreLeavesOutIsCounted() = withStore { store, _ ->
        val away = ClassicNgRule("away", ClassicNgKind.CATALOG_WORD, "no-such-board", "x", 1)
        val payload = ClassicSettingsBackup(
            exportedAtEpochMillis = 1, workspace = null,
            tabs = listOf(tab(1), tab(2).copy(boardKey = "no-such-board")),
            history = listOf(row(1, 50), row(2, 50).copy(boardKey = "no-such-board")),
            catalogPreferences = listOf(ClassicCatalogPreference("no-such-board")),
            ngRules = listOf(away), toolbars = listOf(ClassicToolbarBackup(ClassicToolbarSurface.THREAD.name, emptyList())),
        )
        val report = store.importSettingsBackup(encodeCompatSettingsBackup(payload), restoreUserSettings = true, restoreNgRules = true)
        assertEquals(ClassicRestoreLeftOut(tabs = 1, history = 1, boardSettings = 1, ngRules = 1, toolbars = 1), report.leftOut)
    }

    @Test fun everyFileMadeCanBeRestoredAndTheRowsLeftOutOfItAreCounted() {
        val good = ClassicSettingsBackup(exportedAtEpochMillis = 1, boards = listOf(board), tabs = listOf(tab(1)), history = listOf(row(1, 50)))
        val badRows = listOf(
            good.copy(tabs = good.tabs + tab(2).copy(threadNo = "3")), good.copy(tabs = good.tabs + tab(2).copy(replyCount = -1)),
            good.copy(tabs = good.tabs + tab(2).copy(key = "odd")), good.copy(history = good.history + row(2, 50).copy(originalUrl = "x")),
            good.copy(history = good.history + row(2, -1)),
        )
        assertEquals(0, encodeSettingsBackupPart(good, SettingsBackupPart.SETTINGS).unrestorableRows)
        badRows.forEachIndexed { index, stored ->
            val file = encodeSettingsBackupPart(stored, SettingsBackupPart.SETTINGS)
            val read = decodeCompatSettingsBackup(file.payload)
            assertEquals(1, file.unrestorableRows, "case $index")
            assertEquals(listOf(tab(1).key) to listOf(url(1)), read.tabs.map { it.key } to read.history.map { it.canonicalUrl }, "case $index")
        }
    }

    @Test fun asManyNgRulesAsCanBeStoredFitTheirFile() {
        val all = ClassicSettingsBackup(exportedAtEpochMillis = 1, boards = listOf(board),
            ngRules = List(MAX_COMPAT_NG_RULES) { ClassicNgRule(classicNgRuleId(ClassicNgKind.CATALOG_WORD, boardKey, "ふつうの長さのワード$it"),
                ClassicNgKind.CATALOG_WORD, boardKey, "ふつうの長さのワード$it", it.toLong(), memo = "メモ".repeat(20)) })
        val file = encodeSettingsBackupPart(all, SettingsBackupPart.WATCH_AND_NG)
        assertEquals(MAX_COMPAT_NG_RULES, decodeCompatWatchNgBackup(file.payload).ngRules.size)
    }

    @Test fun theToolbarsSaidToBeRestoredAreTheOnesWritten() = withStore { store, _ ->
        val surface = ClassicToolbarSurface.entries.first()
        val fits = ClassicToolbarBackup(surface.name, classicToolbarMaster(surface).mapIndexed { index, item ->
            ClassicToolbarBackupItem(item.key, index, active = true)
        })
        val report = store.importSettingsBackup(
            backup(toolbars = listOf(fits, ClassicToolbarBackup(surface.name, emptyList()))),
            restoreUserSettings = true, restoreNgRules = false
        )
        assertEquals(1, report.toolbarsImported)
    }

    @Test fun aThreadRuleMovedInTheWatchAndNgFileFindsItsThreadOnAnotherDevice() {
        val rule = ClassicNgRule("rule-1", ClassicNgKind.THREAD_WORD, compatTabKey(url(7)), "テスト", createdAtEpochMillis = 1)
        var file = ""
        withStore { store, _ ->
            store.openTab(tab(7))
            assertTrue(store.upsertNgRule(rule))
            file = store.exportSettingsBackupPart(SettingsBackupPart.WATCH_AND_NG).payload
        }
        withStore { store, _ ->
            // The same board, the thread not open here.
            store.importSettingsBackup(encodeCompatSettingsBackup(decodeCompatWatchNgBackup(file)),
                restoreUserSettings = true, restoreNgRules = true)
            assertEquals(listOf(rule.id), store.ngRules.first().map { it.id }, "kept for when the thread is opened")
        }
    }

    @Test fun aThreadRuleOfAnAimogeThreadMovesInTheWatchAndNgFile() {
        // A rule on an あいもげ thread: the file was refused whole when written (the thread taken for a broken address), and
        // a file holding it was refused when read.
        val aimogeBoard = "https://nijiurachan.net/b/img/"
        val aimogeBoardKey = compatBoardKey(aimogeBoard)
        val threadUrl = "${aimogeBoard}thread/0b1c2d3e-4f50-4617-8899-aabbccddeeff"
        val thread = ClassicTab(compatTabKey(threadUrl), threadUrl, threadUrl, aimogeBoardKey, "あいもげ", "0b1c2d3e-4f50-4617-8899-aabbccddeeff",
            "題", insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
        val rule = ClassicNgRule("rule-aimoge", ClassicNgKind.THREAD_WORD, compatTabKey(threadUrl), "テスト", createdAtEpochMillis = 1)
        var file = ""
        withStore { store, _ ->
            store.upsertBoard(ClassicBoard(aimogeBoardKey, "あいもげ", aimogeBoard, aimogeBoard, 1))
            store.openTab(thread)
            assertTrue(store.upsertNgRule(rule))
            file = store.exportSettingsBackupPart(SettingsBackupPart.WATCH_AND_NG).payload
        }
        assertEquals(listOf(threadUrl), decodeCompatWatchNgBackup(file).ngRuleThreads)
        withStore { store, _ ->
            store.upsertBoard(ClassicBoard(aimogeBoardKey, "あいもげ", aimogeBoard, aimogeBoard, 1))
            store.importSettingsBackup(encodeCompatSettingsBackup(decodeCompatWatchNgBackup(file)),
                restoreUserSettings = true, restoreNgRules = true)
            assertEquals(listOf(rule.id), store.ngRules.first().map { it.id }, "kept for when the thread is opened")
        }
    }

    @Test fun aWatchAndNgFileOfAnotherBoardStillKeepsNoRuleOfIt() {
        val otherBoard = "https://img.2chan.net/b/"
        val otherUrl = "${otherBoard}res/7.htm"
        val payload = ClassicSettingsBackup(
            exportedAtEpochMillis = 1,
            ngRules = listOf(ClassicNgRule("rule-2", ClassicNgKind.THREAD_WORD, compatTabKey(otherUrl), "テスト", createdAtEpochMillis = 1)),
            ngRuleThreads = listOf(otherUrl)
        )
        withStore { store, _ ->
            store.importSettingsBackup(encodeCompatSettingsBackup(payload), restoreUserSettings = true, restoreNgRules = true)
            assertEquals(emptyList(), store.ngRules.first(), "a board not here keeps no rule, as before")
        }
    }
}
