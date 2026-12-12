package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.aimoge.withAimoge
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.shareddata.AIMOGE_BOARDS_STAGE_ID
import com.valoser.futacha.shared.state.shareddata.SharedDataMigrations
import com.valoser.futacha.shared.state.shareddata.reconcileSharedBoards
import com.valoser.futacha.shared.ui.futaber.FutaberAiEffect
import com.valoser.futacha.shared.ui.futaber.futaberAiBoardEffectMessage
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Board lists that the store did not save, in the callers outside the board screens: nothing goes on as if they were
 * saved (the sync's record, a migration counted as done, the AI's 「しました」).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoardSavesNotMadeTest {
    private val board = BoardSummary("b", "may", "", "https://may.2chan.net/b/futaba.php", "")

    /**
     * The sync stops before recording the pass as done when the mode's board list is not saved. Before, the record said
     * the store's board was in the list; the next pass took it for one the person deleted and deleted it from the
     * store too, so the board was gone from both.
     */
    @Test
    fun aBoardTheListCouldNotTakeIsNotDeletedByTheNextPass() = runBlocking {
        val root = Files.createTempDirectory("futacha-unsaved-sync").toFile()
        try {
            val compat = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
            compat.importModernBoards(listOf(board))
            val storage = FakePlatformStateStorage()
            val state = AppStateStore(storage)
            val other = BoardSummary("img", "img", "", "https://img.2chan.net/b/futaba.php", "")
            state.setBoards(listOf(other))
            storage.failBoardsUpdate = true
            assertFailsWith<IllegalStateException> { reconcileSharedBoards(state, compat, SharedBoardSide.APP_STATE) }
            assertEquals(listOf(other.url), state.boards.first().map { it.url })
            storage.failBoardsUpdate = false
            reconcileSharedBoards(state, compat, SharedBoardSide.APP_STATE)
            assertTrue(state.boards.first().any { it.url == board.url }, "the next pass adds the board to the list")
            assertTrue(compat.boards.first().any { it.canonicalUrl == "https://may.2chan.net/b/" }, "and the store keeps it")
        } finally {
            root.deleteRecursively()
        }
    }

    /** The あいもげ board move is not counted as done when its boards were not saved: it stays to run again. */
    @Test
    fun aMigrationWhoseBoardsAreNotSavedIsNotCountedAsDone() = runBlocking {
        val old = BoardSummary("nijiurachan", "あいもげ", "", "https://nijiurachan.net/b/aimoge/futaba.php", "")
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.setBoards(listOf(board, old))
        withAimoge(enabled = true) {
            val stage = SharedDataMigrations.stagesFor(store).first { it.id == AIMOGE_BOARDS_STAGE_ID }
            val legacy = stage.readLegacy()
            storage.failBoardsUpdate = true
            assertFailsWith<IllegalStateException> { runBlocking { stage.migrate(legacy) } }
            assertEquals(legacy, stage.readLegacy(), "still there to move")
        }
    }

    /** futaber's AI says 「追加しました」 / 「削除しました」 only for a change that was saved. */
    @Test
    fun theAiBoardCommandsSayTheyFailedWhenNothingWasSaved() = runBlocking {
        val add = FutaberAiEffect.AddBoard("趣味", "https://may.2chan.net/hobby/futaba.php")
        val delete = FutaberAiEffect.DeleteBoard(board)
        assertEquals("板「趣味」を保存できませんでした", futaberAiBoardEffectMessage(add, "追加しました") { false })
        assertEquals("板「may」を削除できませんでした", futaberAiBoardEffectMessage(delete, "削除しました") { false })
        assertEquals("追加しました", futaberAiBoardEffectMessage(add, "追加しました") { true })
        assertEquals("削除しました", futaberAiBoardEffectMessage(delete, "削除しました") { true })
    }
}
