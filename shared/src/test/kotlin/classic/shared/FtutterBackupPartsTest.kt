package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.room.history.RoomHistoryStoreFixture
import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.ui.ftutter.FtutterPrefValue
import com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite
import com.valoser.futacha.shared.ui.ftutter.applyFtutterBackup
import com.valoser.futacha.shared.ui.ftutter.ftutterBackupPlan
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An import whose history could not be written, or whose tab rows were not taken: the settings are in, the other parts
 * still come in, and the notice names what is missing. It said only that nothing could be imported, with the settings
 * changed already; and a tab row that was not written was not told at all.
 */
@RunWith(RobolectricTestRunner::class)
class FtutterBackupPartsTest {
    private val tables = RoomHistoryStoreFixture("ftutter-backup-parts-test.db")

    @AfterTest fun closeTables() = tables.close()

    private val shared = "https://may.2chan.net/b/res/1.htm"
    private val outside = "https://www.example.com/x/res/2.htm"

    private fun import(historyFails: Boolean, refused: Set<String>, check: suspend (settings: Map<String, String>, rows: Map<String, String>, tabs: List<String>, notice: String) -> Unit) {
        val real = checkNotNull(tables.store(null, "AppStateStore"))
        var failing = false
        val store = object : AppStateHistoryStore by real {
            override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
                if (failing) error("the disk is full")
                real.persistHistorySnapshot(history)
            }
        }
        SingleMode.withStores(historyStore = store) { compat, state ->
            val plan = ftutterBackupPlan(mapOf(
                "useGesture" to FtutterPrefValue.Bool(false),
                "tabs" to FtutterPrefValue.Texts(listOf(shared, outside)),
                "rirekiUrlList" to FtutterPrefValue.Texts(listOf(shared)),
                shared to FtutterPrefValue.Text("""{"title":"スレ","resuSuu":3}"""),
            ), SingleMode.boards, emptyList(), emptyMap(), now = 1_000)
            val settings = mutableMapOf<String, String>()
            val rows = mutableMapOf<String, String>()
            var notice: String? = null
            failing = historyFails
            val job = SupervisorJob(currentCoroutineContext()[Job])
            applyFtutterBackup(
                plan = plan,
                editPreferenceNow = { key, edit ->
                    if (key in refused) FtutterStoredWrite.Failed
                    else edit(rows[key])?.let { rows[key] = it.value; FtutterStoredWrite.Written } ?: FtutterStoredWrite.Unchanged
                },
                importPreferences = { edits -> edits.forEach { (key, edit) -> edit(null)?.let { settings[key] = it.value } } },
                mediaServices = null, noticeRef = StateRef({ notice }, { notice = it }), preferences = emptyMap(),
                savePreference = { _, _ -> error("the importer writes the settings") },
                scope = LastingWork.onTheTestsScope(CoroutineScope(currentCoroutineContext() + job)),
                stateStore = state, tabStore = compat, boards = SingleMode.boards, history = emptyList(),
            )
            job.children.forEach { it.join() }
            job.cancel()
            failing = false
            check(settings, rows, compat.tabs.first().map { it.canonicalUrl }, checkNotNull(notice))
        }
    }

    @Test fun everyPartIsInAndNothingIsSaidMissing() = import(historyFails = false, refused = emptySet()) { settings, rows, tabs, notice ->
        assertEquals("false", settings[FtutterKeys.USE_GESTURE])
        assertEquals(listOf(shared), tabs)
        assertEquals(listOf(outside), decodeFtutterList(rows[FtutterKeys.TABS]))
        assertEquals("取り込みました", notice)
    }

    @Test fun aHistoryThatCouldNotBeWrittenIsNamedAndTheTabsStillComeIn() = import(historyFails = true, refused = emptySet()) { settings, rows, tabs, notice ->
        assertEquals("false", settings[FtutterKeys.USE_GESTURE])
        assertEquals(listOf(shared), tabs)
        assertEquals(listOf(outside), decodeFtutterList(rows[FtutterKeys.TABS]))
        assertTrue(notice.startsWith("一部を取り込みました") && notice.contains("履歴"), notice)
    }

    @Test fun aTabRowThatWasNotWrittenIsTold() = import(historyFails = false, refused = setOf(FtutterKeys.TABS)) { _, _, tabs, notice ->
        assertEquals(listOf(shared), tabs)
        assertTrue(notice.startsWith("一部を取り込みました") && notice.contains("タブ 1件"), notice)
    }
}
