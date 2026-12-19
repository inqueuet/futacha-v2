package com.valoser.futacha.shared.classic.aimoge

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/** AM-B5: while あいもげ is off, a backup holding あいもげ boards is restored whole (kept, not shown) and does not fail. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AimogeDesktopHiddenRestoreTest {
    private val fUrl = "https://may.2chan.net/b/"
    private val aUrl = "https://nijiurachan.net/b/aimoge/"
    private val fBoard = ClassicBoard(compatBoardKey(fUrl), "may", fUrl, "${fUrl}futaba.php", 0)
    private val aBoard = ClassicBoard(compatBoardKey(aUrl), "あいもげ", aUrl, aUrl, 1)
    private val aThread = "${aUrl}thread/0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
    /** A row's thread number is its thread's: the あいもげ UUID, or the Futaba number. */
    private fun threadIdOf(url: String) = if ("/thread/" in url) url.substringAfter("/thread/") else url.substringAfterLast("/res/").removeSuffix(".htm")

    @Test
    fun aSiteBoardsBackupIsKeptWhileOff() = runBlocking {
        val before = AimogeAvailability.sitesEnabled
        AimogeAvailability.sitesEnabled = false
        try {
            val payload = encodeCompatSettingsBackup(
                ClassicSettingsBackup(
                    exportedAtEpochMillis = 1L,
                    boards = listOf(fBoard, aBoard),
                    tabs = listOf(ClassicTab(
                        key = compatTabKey(aThread), canonicalUrl = aThread, originalUrl = aThread, boardKey = aBoard.key,
                        boardName = aBoard.name, threadNo = threadIdOf(aThread), title = "t", insertedAtEpochMillis = 1L,
                        contentUpdatedAtEpochMillis = 1L
                    )),
                    history = listOf(ClassicHistoryEntry(
                        canonicalUrl = aThread, originalUrl = aThread, boardKey = aBoard.key, boardName = aBoard.name,
                        threadNo = threadIdOf(aThread), title = "t", contentUpdatedAtEpochMillis = 1L
                    )),
                    ngRules = listOf(ClassicNgRule("a", ClassicNgKind.CATALOG_WORD, aBoard.key, "w", 1L))
                )
            )
            assertTrue("siteBoards" in payload)
            val store = androidCompatibilityStore(JvmFileSystem(Files.createTempDirectory("aimoge-hidden").toFile()))
            store.importSettingsBackup(payload)
            assertTrue(store.boards.first().any { it.key == aBoard.key }, "board kept")
            assertTrue(store.tabs.first().any { it.canonicalUrl == aThread }, "tab kept")
            assertTrue(store.history.first().any { it.canonicalUrl == aThread }, "history kept")
            assertTrue(store.ngRules.first().any { it.id == "a" }, "rule kept")
            // Writing it back out keeps the あいもげ part too.
            assertTrue("siteBoards" in store.exportSettingsBackup())
        } finally {
            AimogeAvailability.sitesEnabled = before
        }
    }
}
