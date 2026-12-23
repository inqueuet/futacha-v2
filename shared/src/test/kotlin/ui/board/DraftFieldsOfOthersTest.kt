package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ふたちゃ's draft write keeps what the row holds that the form did not change: the delete key としあき(仮) writes, and a
 * picture this screen did not change (one it could not read, one another mode set since). Before, the write put back
 * this screen's copy read earlier: a key changed since, or a row removed since, got the old key, and the picture the
 * screen could not read was saved away.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class DraftFieldsOfOthersTest {
    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)
    private val owner = FutachaDraftOwner.Reply(tabKey)

    private fun withStore(block: suspend (AndroidCompatibilityStore, JvmFileSystem, File) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("futacha-draft-others").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
            store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            block(store, fileSystem, directory)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    private fun row(comment: String, key: String = "", uri: String? = null) = ClassicReplyDraft(
        tabKey = tabKey, name = "", email = "", subject = "", comment = comment, attachmentUri = uri,
        attachmentIsHandwriting = false, deleteKey = key, updatedAtEpochMillis = 1L,
    )

    private fun attachmentFiles(directory: File): List<File> =
        File(directory, "private/compat_post_attachments").walkTopDown().filter { it.isFile }.toList()

    @Test fun aDeleteKeyChangedSinceTheReadStays() = withStore { store, fs, _ ->
        store.saveDraft(row("本文", key = "old"))
        val session = FutachaDraftSession()
        val _ = loadFutachaDraft(store, fs, owner, session)
        val _ = store.editDraft(tabKey) { it?.copy(deleteKey = "new") }
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文と続き"), session))
        assertEquals("new", store.loadDraft(tabKey)?.deleteKey)
        assertEquals("本文と続き", store.loadDraft(tabKey)?.comment)
    }

    @Test fun aRowRemovedSinceTheReadGetsNoKeyFromTheScreen() = withStore { store, fs, _ ->
        store.saveDraft(row("本文", key = "old"))
        val session = FutachaDraftSession()
        val _ = loadFutachaDraft(store, fs, owner, session)
        store.deleteDraft(tabKey)
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文と続き"), session))
        assertEquals("", store.loadDraft(tabKey)?.deleteKey)
    }

    @Test fun aPictureThatCouldNotBeReadStaysWithAnEditOfTheText() = withStore { store, fs, _ ->
        store.saveDraft(row("本文", uri = "kept-picture"))
        // The screen read the row, but not its picture.
        val session = FutachaDraftSession().apply {
            storedDraftRead = true
            locator = "kept-picture"
            pictureNotRead = PictureNotRead(isHandwriting = false)
        }
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文と続き"), session))
        assertEquals("kept-picture", store.loadDraft(tabKey)?.attachmentUri)
        // Emptied text too: the picture alone keeps the row.
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(), session))
        assertEquals("kept-picture", store.loadDraft(tabKey)?.attachmentUri)
    }

    @Test fun aPictureAnotherModeSetSinceTheReadStays() = withStore { store, fs, _ ->
        store.saveDraft(row("本文"))
        val session = FutachaDraftSession()
        val _ = loadFutachaDraft(store, fs, owner, session)
        val _ = store.editDraft(tabKey) { it?.copy(attachmentUri = "other-mode-picture") }
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文と続き"), session))
        assertEquals("other-mode-picture", store.loadDraft(tabKey)?.attachmentUri)
    }

    @Test fun takingOffThePictureReadLeavesOneAnotherModeSetSince() = withStore { store, fs, directory ->
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        val picture = ImageData(byteArrayOf(1, 2, 3), "a.png")
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文", image = picture), session))
        val _ = store.editDraft(tabKey) { it?.copy(attachmentUri = "other-mode-picture") }
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文"), session))
        assertEquals("other-mode-picture", store.loadDraft(tabKey)?.attachmentUri)
        assertTrue(attachmentFiles(directory).isEmpty(), "this screen's own file, no longer named, goes")
    }

    @Test fun aPictureTheFormTookOffGoesWithItsFile() = withStore { store, fs, directory ->
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        val picture = ImageData(byteArrayOf(1, 2, 3), "a.png")
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文", image = picture), session))
        assertNotNull(store.loadDraft(tabKey)?.attachmentUri)
        assertEquals(1, attachmentFiles(directory).size)
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文"), session))
        assertNull(store.loadDraft(tabKey)?.attachmentUri)
        assertTrue(attachmentFiles(directory).isEmpty())
        // Emptied: the row goes.
        assertEquals(FutachaDraftWrite.Deleted, persistFutachaDraft(store, fs, owner, FutachaDraftFields(), session))
        assertNull(store.loadDraft(tabKey))
    }
}
