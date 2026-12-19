@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** D1 on the Android store (D-B1): see [aRestoredBoardAndItsRowsSurviveTheBoardSynchronizationOfEveryMode]. */
@RunWith(AndroidJUnit4::class)
class SharedRestoredBoardsInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * D1 (D-B1, docs/futaber-evolution-data-2026-10-31.md §4.1): a board restored into this store (a settings backup, the
     * old toshiaki reference app's files), with what hangs under it, survives the board synchronization of the AppState modes and
     * of としあき(仮), with this store's real cascade. The AppState modes' bridge used to delete it (and, by the foreign
     * keys, its tab, history, board NG rule and new-thread draft) because the AppState list did not have it. A deletion
     * in the mode's own list still takes it from both.
     *
     * 12-S6 (docs/archive/v2-phase13-design-12-S6.md §8-10): the same on the one table of an imported device (the AppState list
     * in compat_board, the passes in the store), with the same expectations.
     */
    @Test
    fun aRestoredBoardAndItsRowsSurviveTheBoardSynchronizationOfEveryMode() = runBlocking {
        for (onTable in listOf(false, true)) {
            for (usesAppStateData in listOf(true, false)) {
                for (legacy in listOf(false, true)) checkRestoredBoardSurvives(usesAppStateData, legacy, onTable)
            }
        }
    }

    private suspend fun checkRestoredBoardSurvives(usesAppStateData: Boolean, legacy: Boolean, onTable: Boolean) = coroutineScope {
        val name = "compat_d1_${System.nanoTime()}.db"
        val compat = AndroidCompatibilityStore(context, databaseName = name)
        val storage = com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage()
        val state = if (onTable) {
            val table = com.valoser.futacha.shared.state.AppStateBoardRoute.Table(
                com.valoser.futacha.shared.state.room.compat.RoomBoardStore(compat)
            )
            com.valoser.futacha.shared.state.AppStateStore(storage, boardStore = object : com.valoser.futacha.shared.state.AppStateBoardStore {
                override fun start(scope: kotlinx.coroutines.CoroutineScope) = Unit
                override suspend fun route(): com.valoser.futacha.shared.state.AppStateBoardRoute = table
            })
        } else {
            com.valoser.futacha.shared.state.AppStateStore(storage)
        }
        val label = "onTable=$onTable appState=$usesAppStateData legacy=$legacy"
        val may = com.valoser.futacha.shared.model.BoardSummary("b", "may", "", "https://may.2chan.net/b/futaba.php", "")
        val imgUrl = "https://img.2chan.net/b/"
        val imgKey = compatBoardKey(imgUrl)
        val thread = "${imgUrl}res/200.htm"
        val tab = ClassicTab(compatTabKey(thread), thread, thread, imgKey, "img", "200", "スレ",
            insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
        suspend fun synchronizeUntil(timeoutMillis: Long = 10_000, done: suspend () -> Boolean): Boolean {
            val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
            val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                com.valoser.futacha.shared.state.shareddata.bridgeProfileBoardsAndHistory(state, compat, usesAppStateData) { _, error -> failures += error }
            }
            val reached = kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) {
                while (!done()) kotlinx.coroutines.delay(20)
                kotlinx.coroutines.delay(150)
                true
            } ?: false
            job.cancelAndJoin()
            assertTrue("$label: ${failures.toList()}", failures.isEmpty())
            return reached
        }
        try {
            compat.initialize()
            if (onTable) {
                compat.takeBoardsAsOnTableForTest()
                state.startBoardStoreChoice()
                assertTrue(label, state.boardRoute() is com.valoser.futacha.shared.state.AppStateBoardRoute.Table)
            }
            state.setBoards(listOf(may))
            compat.upsertBoards(com.valoser.futacha.shared.classic.modernBoardsToCompatibility(listOf(may)))
            synchronizeUntil(timeoutMillis = 500) { false }
            if (legacy) {
                com.valoser.futacha.shared.ui.toshiaki.importCompatLegacyBackupData(
                    compat,
                    listOf(
                        com.valoser.futacha.shared.classic.ClassicLegacyBackupData(
                            fileType = "keyword",
                            boards = listOf(com.valoser.futacha.shared.classic.ClassicLegacyBoardRecord("img", imgUrl, imgUrl, 0)),
                            catalogNgWords = listOf(com.valoser.futacha.shared.classic.ClassicLegacyScopedWord(com.valoser.futacha.shared.classic.ClassicLegacyBoardScope.Board(imgUrl), "荒らし"))
                        )
                    ),
                    compat.boards.first()
                )
                compat.openTab(tab)
            } else {
                compat.importSettingsBackup(
                    encodeCompatSettingsBackup(
                        com.valoser.futacha.shared.classic.ClassicSettingsBackup(
                            exportedAtEpochMillis = 1,
                            boards = listOf(ClassicBoard(imgKey, "img", imgUrl, imgUrl, 0)),
                            tabs = listOf(tab),
                            ngRules = listOf(
                                ClassicNgRule(
                                    com.valoser.futacha.shared.classic.classicNgRuleId(ClassicNgKind.CATALOG_WORD, imgKey, "荒らし"),
                                    ClassicNgKind.CATALOG_WORD, imgKey, "荒らし", 2
                                )
                            ),
                            workspace = null
                        )
                    )
                )
            }
            compat.saveBuildDraft(com.valoser.futacha.shared.classic.ClassicBuildDraft(imgKey, comment = "下書き", updatedAtEpochMillis = 3))
            assertTrue(label, synchronizeUntil { state.boards.first().any { it.url.startsWith(imgUrl) || it.id == imgKey } })
            val lost = buildList {
                if (compat.boards.first().none { it.key == imgKey }) add("the board")
                if (compat.tabs.first().none { it.key == tab.key }) add("its tab")
                if (compat.ngRules.first().none { it.scopeKey == imgKey }) add("its NG rule")
                if (compat.loadBuildDraft(imgKey)?.comment != "下書き") add("its draft")
            }
            assertEquals(label, emptyList<String>(), lost)
            if (usesAppStateData) {
                state.updateBoards { boards -> boards.filterNot { it.url.startsWith(imgUrl) || it.id == imgKey } }
            } else {
                compat.deleteBoard(imgKey)
            }
            assertTrue(label, synchronizeUntil {
                state.boards.first().none { it.url.startsWith(imgUrl) || it.id == imgKey } && compat.boards.first().none { it.key == imgKey }
            })
            synchronizeUntil(timeoutMillis = 500) { false }
            assertTrue("$label: stays deleted", state.boards.first().none { it.url.startsWith(imgUrl) || it.id == imgKey })
            assertTrue("$label: its tab went with it", compat.tabs.first().none { it.boardKey == imgKey })
        } finally {
            state.close()
            compat.closeForTest()
            context.deleteDatabase(name)
        }
    }
}
