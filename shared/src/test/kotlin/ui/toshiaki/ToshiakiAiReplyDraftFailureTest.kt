package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * としあき's AI reply opens the form only with the draft the request wrote: a read or a write of the draft that fails is
 * the answer, so the screen tells it and keeps the form shut. Before, the failure was only logged and the form opened
 * with the old body and picture as if they were the request's.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ToshiakiAiReplyDraftFailureTest {
    private val command = FutachaAiCommand(FutachaAiAction.DraftReply, mapOf("comment" to "AIの本文"))

    private val url = "https://may.2chan.net/b/res/1.htm"
    private val tab = com.valoser.futacha.shared.site.compatTabKey(url)

    private fun <T> withStore(block: suspend (ClassicStore) -> T): T = runBlocking {
        val root = Files.createTempDirectory("futacha-ai-reply").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            store.importModernBoards(listOf(com.valoser.futacha.shared.model.BoardSummary("may-b", "二次元裏", "", "https://may.2chan.net/b/futaba.php", "")))
            val boardKey = com.valoser.futacha.shared.site.compatBoardKey("https://may.2chan.net/b/")
            store.addTabsIfAbsent(listOf(com.valoser.futacha.shared.classic.ClassicTab(
                tab, url, url, boardKey, "二次元裏", "1", "t1", replyCount = 1, insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L
            )))
            block(store)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aSavedDraftOpensTheForm() = withStore { store ->
        assertTrue(persistCompatPlatformAiReplyDraft(store, tab, command).isSuccess)
        assertEquals("AIの本文", store.loadDraft(tab)?.comment)
    }

    @Test
    fun aWriteOrAReadThatFailsKeepsTheFormShut() = withStore { real ->
        val failingWrite = object : ClassicStore by real {
            override suspend fun saveDraft(draft: ClassicReplyDraft) = throw IOException("disk full")
        }
        assertTrue(persistCompatPlatformAiReplyDraft(failingWrite, tab, command).isFailure)
        val failingRead = object : ClassicStore by real {
            override suspend fun loadDraft(tabKey: String): ClassicReplyDraft? = throw IOException("unreadable")
        }
        assertTrue(persistCompatPlatformAiReplyDraft(failingRead, tab, command).isFailure)
    }
}
