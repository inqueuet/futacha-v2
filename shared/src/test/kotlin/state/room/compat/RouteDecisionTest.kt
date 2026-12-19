package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.ClassicHistoryRows
import com.valoser.futacha.shared.state.room.MigrationStamp
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which rows a compatibility store uses (the boards and としあき(仮)'s history, on the table once imported) is decided
 * once, and only after every read the decision needs went through. Each such read fails once, in turn: the use that hit it
 * fails, and the next use decides as a store with no failure would.
 *
 * Before 2026-12-15 the "decided" mark was set before the reads, so one failed read kept the store on the other rows
 * (the imported boards and history unseen) until the process ended.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class RouteDecisionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun eachReadOfTheDecisionFailingOnceLeavesItToTheNextUse() = runBlocking {
        val failed = mutableMapOf<AndroidCompatibilityStore.DecisionRead, Int>()
        for (point in AndroidCompatibilityStore.DecisionRead.entries) {
            val root = Files.createTempDirectory("futacha-route-decision").toFile()
            val name = "route-decision-${System.nanoTime()}.db"
            context.deleteDatabase(name)
            try {
                val first = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
                first.withSqlForTest { sql ->
                    for (source in listOf(ClassicHistoryRows.SOURCE, AppBoardsSource.SOURCE)) {
                        sql.execSQL("INSERT INTO ${MigrationStamp.IMPORT_TABLE}(source, imported_at, rows) VALUES(?, 1, 0)", arrayOf(source))
                    }
                }
                first.closeForTest()

                val store = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
                var armed = true
                store.decisionReadForTest = { read ->
                    if (armed && read == point) {
                        armed = false
                        failed.merge(point, 1, Int::plus)
                        error("the read of $point failed")
                    }
                }
                try {
                    val firstUse = runCatching { store.historyOnTableDecided() }
                    assertTrue(firstUse.isFailure, "$point: the use that hit the failed read fails")
                    assertEquals(true, store.historyOnTableDecided(), "$point: the history is on the table")
                    assertEquals(true, store.appBoardsImported(), "$point: the boards are on the table")
                } finally {
                    store.closeForTest()
                }
            } finally {
                context.deleteDatabase(name)
                root.deleteRecursively()
            }
        }
        val missed = AndroidCompatibilityStore.DecisionRead.entries.filter { (failed[it] ?: 0) == 0 }
        assertTrue(missed.isEmpty(), "every read was made to fail once: $missed got none")
    }
}
