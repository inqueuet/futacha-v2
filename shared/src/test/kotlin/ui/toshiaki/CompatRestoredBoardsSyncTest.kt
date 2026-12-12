package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.modernBoardsToCompatibility
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.shareddata.mergeRestoredBoardsIntoAppState

/**
 * M2: a restored backup's boards live only in the compatibility store, and in ふたちゃ / ふたばー風 the board mirror drops
 * what the AppStateStore does not have at its next change. The restore adds them to the AppStateStore first.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatRestoredBoardsSyncTest {
    private val may = BoardSummary("may", "虹裏", "", "https://may.2chan.net/b/", "")
    private val img = ClassicBoard(
        key = com.valoser.futacha.shared.site.compatBoardKey("https://img.2chan.net/b/"),
        name = "img",
        canonicalUrl = "https://img.2chan.net/b/",
        originalUrl = "https://img.2chan.net/b/",
        sortOrder = 1
    )

    private fun <T> withStores(block: suspend (AndroidCompatibilityStore, AppStateStore) -> T): T = runBlocking {
        val directory = Files.createTempDirectory("restored-boards-sync").toFile()
        val compat = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            compat.initialize()
            val appState = AppStateStore(FakePlatformStateStorage())
            appState.setBoards(listOf(may))
            compat.upsertBoards(modernBoardsToCompatibility(listOf(may)))
            block(compat, appState)
        } finally {
            compat.close()
            directory.deleteRecursively()
        }
    }

    /** What the AppState-side board mirror keeps: every compatibility board the AppStateStore does not have is dropped. */
    private fun mirrorKeeps(appState: List<BoardSummary>): Set<String> =
        modernBoardsToCompatibility(appState).mapTo(HashSet()) { it.key }

    private suspend fun restoreBackupWithImg(compat: AndroidCompatibilityStore) {
        val mayCompat = modernBoardsToCompatibility(listOf(may)).single()
        val backup = ClassicSettingsBackup(exportedAtEpochMillis = 1L, boards = listOf(mayCompat, img))
        compat.importSettingsBackup(encodeCompatSettingsBackup(backup), restoreUserSettings = true, restoreNgRules = false)
    }

    @Test
    fun aRestoredBoardIsAddedToTheAppStateBoardsSoTheMirrorKeepsIt() = withStores { compat, appState ->
        restoreBackupWithImg(compat)
        assertTrue(compat.boards.first().any { it.key == img.key }, "the restore must have brought the board")
        // Without the merge the mirror would delete it (the defect).
        assertFalse(img.key in mirrorKeeps(appState.boards.first()))

        mergeRestoredBoardsIntoAppState(compat, appState)

        val boards = appState.boards.first()
        assertEquals(listOf("may"), boards.map { it.id }.take(1), "the boards already there keep their place")
        assertTrue(boards.any { it.url == img.originalUrl }, "the restored board is in the AppStateStore")
        assertTrue(img.key in mirrorKeeps(boards), "the mirror keeps the restored board")
    }

    @Test
    fun nothingIsRemovedFromTheAppStateBoards() = withStores { compat, appState ->
        // A board the compatibility store does not have (the restore replaced its list) is not dropped by the merge.
        val local = BoardSummary("loc", "ローカル", "", "https://dat.2chan.net/b/", "")
        appState.setBoards(listOf(may, local))
        restoreBackupWithImg(compat)

        mergeRestoredBoardsIntoAppState(compat, appState)

        val urls = appState.boards.first().map { it.url }
        assertTrue(may.url in urls && local.url in urls && img.originalUrl in urls)
        assertEquals(urls.size, urls.toSet().size, "no board is added twice")
    }

    @Test
    fun mergingTwiceChangesNothingTheSecondTime() = withStores { compat, appState ->
        restoreBackupWithImg(compat)
        mergeRestoredBoardsIntoAppState(compat, appState)
        val once = appState.boards.first()
        mergeRestoredBoardsIntoAppState(compat, appState)
        assertEquals(once, appState.boards.first())
    }

    @Test
    fun withoutAnAppStateStoreAsInToshiakiNothingIsDone() = withStores { compat, appState ->
        restoreBackupWithImg(compat)
        val before = appState.boards.first()
        mergeRestoredBoardsIntoAppState(compat, null)
        assertEquals(before, appState.boards.first())
    }
}
