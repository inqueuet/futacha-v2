package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Audit 2026-12-08 G09: the stored draft is read in the shared draft queue, behind any earlier write. While it was
 * being read nothing was written, and leaving the screen then dropped what had been typed meanwhile. It is now merged
 * with the stored draft and written after that read.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDraftLeaveWhileLoadingTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)

    @Test
    fun textTypedWhileTheDraftIsReadIsKeptWhenTheScreenIsLeft() {
        val directory = Files.createTempDirectory("futacha-draft-leave").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        val queueHeld = CompletableDeferred<Unit>()
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
                store.saveDraft(ClassicReplyDraft(tabKey, comment = "保存済み", updatedAtEpochMillis = 1L))
            }
            // An earlier write (a picture, say) still in the queue: the screen's read waits behind it.
            FutachaDraftWriter.enqueue { queueHeld.await() }

            var fields by mutableStateOf(FutachaDraftFields())
            var shown by mutableStateOf(true)
            val form = FutachaDraftFormBinding(sendRecord = FutachaSendRecord(), read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { null })
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                if (shown) {
                    FutachaDraftPersistenceEffect(
                        store, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form, onMessage = {}
                    )
                }
            }}
            compose.waitForIdle()
            fields = FutachaDraftFields(comment = "入力中")
            compose.waitForIdle()
            shown = false
            compose.waitForIdle()

            queueHeld.complete(Unit)
            runBlocking { FutachaDraftWriter.answer { } }

            assertEquals("保存済み\n入力中", runBlocking { store.loadDraft(tabKey)?.comment })
        } finally {
            queueHeld.complete(Unit)
            store.close()
            directory.deleteRecursively()
        }
    }
}
