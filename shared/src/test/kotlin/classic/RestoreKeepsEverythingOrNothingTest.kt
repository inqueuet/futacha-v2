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
            file = store.exportSettingsBackupPart(SettingsBackupPart.WATCH_AND_NG)
        }
        withStore { store, _ ->
            // The same board, the thread not open here.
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
