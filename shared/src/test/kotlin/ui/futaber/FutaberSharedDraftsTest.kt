package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** D-B6: this mode's reply drafts as shared drafts, hanging on the shared tab, without overwriting newer ones. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutaberSharedDraftsTest {
    private val may = BoardSummary("may-b", "二次元裏", "", "https://may.2chan.net/b/futaba.php", "")
    private val tutorial = BoardSummary("t", "チュートリアル", "", "https://www.example.com/t/futaba.php", "")
    private fun draft(key: String, text: String, at: Long) = FutaberDraft(key = key, comment = text, updatedAt = at)

    @Test
    fun onlyTextRepliesOfOfficialBoardsAreShared() {
        val plan = futaberSharedDraftsPlan(
            listOf(draft("r:may-b:1", "本文", 5), draft("r:may-b:2", "", 6), draft("c:may-b", "新規", 7), draft("r:t:3", "x", 8)),
            listOf(may, tutorial)
        )
        assertEquals(setOf(compatTabKey("https://may.2chan.net/b/res/1.htm")), plan.keys)
        assertEquals("本文", plan.values.single().comment)
    }

    @Test
    fun applyingWritesOnlyOnAnExistingTabKeepsANewerDraftAndRemovesWhatWasDiscarded() = runBlocking {
        val root = Files.createTempDirectory("futaber-shared-drafts").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            store.importModernBoards(listOf(may))
            val boardKey = compatBoardKey("https://may.2chan.net/b/")
            fun tab(id: String): ClassicTab {
                val url = "https://may.2chan.net/b/res/$id.htm"
                return ClassicTab(compatTabKey(url), url, url, boardKey, "二次元裏", id, "t$id", replyCount = 1, insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L)
            }
            store.addTabsIfAbsent(listOf(tab("1"), tab("2")))
            val k1 = tab("1").key
            val k2 = tab("2").key
            val k3 = compatTabKey("https://may.2chan.net/b/res/3.htm")
            store.saveDraft(ClassicReplyDraft(k2, comment = "他モードの新しい下書き", updatedAtEpochMillis = 900L))
            val plan = futaberSharedDraftsPlan(
                listOf(draft("r:may-b:1", "ふたばー風", 100), draft("r:may-b:2", "古い", 100), draft("r:may-b:3", "タブ無し", 100)),
                listOf(may)
            )
            store.mirrorModeDrafts(com.valoser.futacha.shared.mode.ExperienceProfile.FUTABER.persistedValue, plan, complete = true)
            assertEquals("ふたばー風", store.loadDraft(k1)?.comment)
            assertEquals("他モードの新しい下書き", store.loadDraft(k2)?.comment)
            assertNull(store.loadDraft(k3))
            // The draft was sent or thrown away: what this mode shared goes, another mode's stays.
            futaberMirrorSharedDrafts(store, emptyList(), listOf(may))
            assertNull(store.loadDraft(k1))
            assertNotNull(store.loadDraft(k2))
            // A sent post takes its shared copy off at once, from the send's own handling, on the app's owner of that
            // work (no screen's scope: a mode switch right after cannot stop it).
            futaberMirrorSharedDrafts(store, listOf(draft("r:may-b:1", "送る本文", 200)), listOf(may))
            assertEquals("送る本文", store.loadDraft(k1)?.comment)
            futaberWithdrawSharedDraft(store, FutaberPostTarget.Reply("may-b", "1", "t1"), listOf(may), FutaberSharedDraftWithdrawals())
            kotlinx.coroutines.withTimeout(10_000) { while (store.loadDraft(k1) != null) kotlinx.coroutines.delay(10) }
            assertNotNull(store.loadDraft(k2))
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}

/** D-B6 (J5): another mode's draft starts the reply when this mode has none. */
class FutaberSharedDraftAdoptionTest {
    private val theirs = ClassicReplyDraft("tab", subject = "題", comment = "他モードの下書き", updatedAtEpochMillis = 5L)

    @Test
    fun theirDraftIsTakenOnlyWhenThereIsNothingOfOurOwnAndNothingTypedYet() {
        assertEquals(FutaberPostStart("題", "他モードの下書き"), futaberSharedDraftToAdopt(null, theirs, "", ""))
        assertEquals(FutaberPostStart("題", "他モードの下書き"), futaberSharedDraftToAdopt(FutaberDraft("k"), theirs, "", ""))
        assertNull(futaberSharedDraftToAdopt(FutaberDraft("k", comment = "自分の"), theirs, "", ""))
        assertNull(futaberSharedDraftToAdopt(null, theirs, "", ">>1\n"))
        assertNull(futaberSharedDraftToAdopt(null, null, "", ""))
        assertNull(futaberSharedDraftToAdopt(null, theirs.copy(subject = "", comment = " "), "", ""))
    }
}
