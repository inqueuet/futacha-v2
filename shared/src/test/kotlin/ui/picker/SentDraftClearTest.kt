package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.ftutter.FtutterDraft
import com.valoser.futacha.shared.ui.ftutter.FtutterDraftAutosave
import com.valoser.futacha.shared.ui.ftutter.FtutterDraftSave
import com.valoser.futacha.shared.ui.ftutter.ftutterDraftStillSent
import com.valoser.futacha.shared.ui.ftutter.ftutterDraftsUpdate
import com.valoser.futacha.shared.ui.ftutter.readFtutterDrafts
import com.valoser.futacha.shared.ui.futaber.FutaberPostTarget
import com.valoser.futacha.shared.ui.futaber.futaberDiscardSentDraft
import com.valoser.futacha.shared.ui.futaber.futaberDraftsWithText
import com.valoser.futacha.shared.ui.toshiaki.removeSentToshiakiDraft
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The clear of a draft after its post went takes the draft only while it still holds the sent text, in every mode that
 * clears one. Before, it took whatever the draft held by then: text typed during the send, or in the post's screen
 * opened again after it was left, was lost.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SentDraftClearTest {
    private val sent = SentText("題", "送った本文", sentAtMillis = 10L)

    @Test fun ftutterClearsOnlyTheSentDraft() {
        val key = "https://may.2chan.net/b/res/1.htm"
        val sentDraft = FtutterDraft(title = "題", comment = "送った本文")
        // As stored by the save before the send: the round trip keeps it equal.
        val stored = readFtutterDrafts(ftutterDraftsUpdate(emptyMap(), key, sentDraft).encoded).items.toMap()
        assertTrue(ftutterDraftStillSent(stored, key, sentDraft, storedAtSend = null))
        val newer = readFtutterDrafts(ftutterDraftsUpdate(emptyMap(), key, sentDraft.copy(comment = "送った本文と続き")).encoded).items.toMap()
        assertFalse(ftutterDraftStillSent(newer, key, sentDraft, storedAtSend = null))
        assertTrue(ftutterDraftStillSent(emptyMap(), key, FtutterDraft(), storedAtSend = null))
        assertFalse(ftutterDraftStillSent(emptyMap(), key, sentDraft, storedAtSend = null), "nothing stored is not the sent text: nothing to clear")
        // The text could not be kept before it went: the older draft still stored goes, one written during the send stays.
        val older = readFtutterDrafts(ftutterDraftsUpdate(emptyMap(), key, sentDraft.copy(comment = "送った")).encoded).items.toMap()
        assertTrue(ftutterDraftStillSent(older, key, sentDraft, storedAtSend = older.getValue(key)))
        assertFalse(ftutterDraftStillSent(newer, key, sentDraft, storedAtSend = older.getValue(key)))
    }

    @Test fun ftutterDoesNotWriteBackTheDraftItOpenedWithUnchanged() = runBlocking {
        val stored = FtutterDraft(comment = "保存済み")
        val asked = mutableListOf<FtutterDraft>()
        val autosave = FtutterDraftAutosave(stored) { d, _ -> asked += d; FtutterDraftSave.Saved }
        assertTrue(autosave.isKept(stored))
        autosave.keep(stored)
        assertTrue(asked.isEmpty())
        autosave.keep(stored.copy(comment = "保存済みと続き"))
        assertEquals(listOf(stored.copy(comment = "保存済みと続き")), asked)
    }

    @Test fun futaberClearsOnlyTheSentDraft() {
        val may = BoardSummary("b1", "may/b", "", "https://may.2chan.net/b/futaba.php", "")
        val boards = listOf(may)
        val target = FutaberPostTarget.Reply(may.id, "7", "t")
        val same = futaberDraftsWithText(emptyList(), target, boards, "題", "送った本文", 11L)
        assertTrue(futaberDiscardSentDraft(same, target, boards, sent).isEmpty())
        val newer = futaberDraftsWithText(emptyList(), target, boards, "題", "送った本文と続き", 12L)
        assertEquals(newer, futaberDiscardSentDraft(newer, target, boards, sent))
        // The autosave was behind the last letters when 送信 was pressed: older than the post.
        assertTrue(futaberDiscardSentDraft(futaberDraftsWithText(emptyList(), target, boards, "題", "送った", 9L), target, boards, sent).isEmpty())
    }

    @Test fun toshiakiClearsOnlyTheSentDraft() = runBlocking {
        val directory = Files.createTempDirectory("sent-draft").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            val boardUrl = "https://may.2chan.net/b/"
            store.upsertBoard(ClassicBoard("bk", "may/b", boardUrl, boardUrl, 0))
            store.openTab(ClassicTab("tk", "${boardUrl}res/1.htm", "${boardUrl}res/1.htm", "bk", "may/b", "1", "スレ",
                insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            fun row(comment: String, at: Long = 11L) = ClassicReplyDraft("tk", "", "", "題", comment, null, false, "", at)
            store.saveDraft(row("送った本文と続き"))
            assertFalse(removeSentToshiakiDraft(store, null, "tk", sent))
            assertEquals("送った本文と続き", store.loadDraft("tk")?.comment)
            store.saveDraft(row("送った本文"))
            assertTrue(removeSentToshiakiDraft(store, null, "tk", sent))
            assertNull(store.loadDraft("tk"))
            store.saveDraft(row("送った", at = 9L))
            assertTrue(removeSentToshiakiDraft(store, null, "tk", sent), "older than the post")
            assertNull(store.loadDraft("tk"))
            assertTrue(removeSentToshiakiDraft(store, null, "tk", sent), "none stored")
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }
}
