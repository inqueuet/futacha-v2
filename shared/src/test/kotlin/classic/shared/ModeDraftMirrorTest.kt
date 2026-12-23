package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.DraftMirrorClaim
import com.valoser.futacha.shared.classic.DraftMirrorRecord
import com.valoser.futacha.shared.classic.DraftMirrorStep
import com.valoser.futacha.shared.classic.ModeDraftText
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.classicDraftMirrorStep
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.mirrorFingerprint
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A mode's copy of its own drafts into the shared reply drafts changes only the rows it wrote (or took over) and still
 * are as it wrote them, only their subject and body, and never brings back a row another mode sent or threw away.
 *
 * Before, the copy took any row with the same subject and body as its own and replaced every field (another mode's
 * name, mail, picture and delete key went), removed whatever row had the key, wrote a removed row again from the old
 * local draft, and its record of what it wrote lived in the screen (a mode switch right after a send left the copy).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ModeDraftMirrorTest {
    private val may = SingleMode.may
    private val profile = ExperienceProfile.FUTABER.persistedValue
    private val tab = SingleMode.tab(may, "1", insertedAt = 1L)

    private class Fixture(var store: AndroidCompatibilityStore, val fileSystem: JvmFileSystem)

    private fun withStore(block: suspend Fixture.() -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("draft-mirror").toFile()
        try {
            val fileSystem = JvmFileSystem(root)
            val store = androidCompatibilityStore(fileSystem, nowMillis = { SingleMode.FIXTURE_NOW_MILLIS })
            store.initialize()
            store.importModernBoards(listOf(may))
            store.addTabsIfAbsent(listOf(tab))
            Fixture(store, fileSystem).block()
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * Another mode's draft with a picture. Its locator is a fixed name (the store keeps it as it is), so the store's
     * statement log is the same in every run: a written picture's file gets a new random name each time.
     */
    private suspend fun Fixture.theirs(comment: String = "他モードの本文", at: Long = 50L): ClassicReplyDraft =
        ClassicReplyDraft(tab.key, name = "名前", email = "sage", subject = "題", comment = comment,
            attachmentUri = "posts/fixed-picture.png", deleteKey = "key", updatedAtEpochMillis = at).also { store.saveDraft(it) }

    private suspend fun Fixture.mirror(local: ModeDraftText?, complete: Boolean = false) =
        store.mirrorModeDrafts(profile, mapOf(tab.key to local), complete)

    @Test
    fun editingATakenOverDraftChangesOnlyItsSubjectAndBody() = withStore {
        val theirs = theirs()
        store.mirrorModeDrafts(profile, emptyMap(), complete = false, claims = listOf(DraftMirrorClaim(tab.key, theirs)))
        mirror(ModeDraftText("題", "他モードの本文に一文字", 100L))
        assertEquals(theirs.copy(comment = "他モードの本文に一文字", updatedAtEpochMillis = 100L), store.loadDraft(tab.key))
    }

    @Test
    fun aRowWithTheSameTextIsNotTakenAndAThrownAwayOwnDraftLeavesIt() = withStore {
        mirror(ModeDraftText("題", "同じ本文", 100L))
        // Another mode gives the same text a picture: the row is theirs now.
        val theirs = theirs(comment = "同じ本文", at = 200L)
        mirror(ModeDraftText("題", "同じ本文", 300L))
        mirror(null)
        assertEquals(theirs, store.loadDraft(tab.key))
    }

    @Test
    fun aWriteBetweenTheMirrorAndTheRemovalIsKept() = withStore {
        mirror(ModeDraftText("", "ふたばー風の本文", 100L))
        val theirs = theirs(comment = "後から書いた別の本文", at = 200L)
        mirror(null, complete = true)
        assertEquals(theirs, store.loadDraft(tab.key))
    }

    @Test
    fun aRowAnotherModeSentIsNotWrittenAgainUntilTheLocalDraftChanges() = withStore {
        val local = ModeDraftText("", "送る前の本文", 100L)
        mirror(local)
        store.deleteDraft(tab.key) // sent in another mode
        mirror(local)
        restart()
        mirror(local, complete = true)
        assertNull(store.loadDraft(tab.key), "the same local draft does not bring it back, after a restart too")
        mirror(local.copy(comment = "書き直した", updatedAtEpochMillis = 400L))
        assertEquals("書き直した", store.loadDraft(tab.key)?.comment)
    }

    @Test
    fun theRecordOutlivesTheScreenSoAWithdrawAfterARestartTakesOffOnlyTheOwnRow() = withStore {
        mirror(ModeDraftText("", "送った本文", 100L))
        restart()
        mirror(null)
        assertNull(store.loadDraft(tab.key))
        val theirs = theirs()
        mirror(null)
        assertEquals(theirs, store.loadDraft(tab.key), "a row the mode never wrote stays")
    }

    @Test
    fun aClaimIsTakenOnlyWhileTheRowIsStillAsSeen() = withStore {
        val seen = theirs()
        val changed = seen.copy(comment = "開いた後に他モードで直した", updatedAtEpochMillis = 70L).also { store.saveDraft(it) }
        store.mirrorModeDrafts(profile, emptyMap(), complete = false, claims = listOf(DraftMirrorClaim(tab.key, seen)))
        mirror(ModeDraftText("題", "ふたばー風の本文", 100L))
        assertEquals(changed, store.loadDraft(tab.key))
    }

    /** Sent or thrown away in this mode: a picture taken over with the row, which this mode never showed, stays. */
    @Test
    fun aPictureTakenOverWithTheRowStaysWhenTheTextGoes() = withStore {
        val theirs = theirs()
        store.mirrorModeDrafts(profile, emptyMap(), complete = false, claims = listOf(DraftMirrorClaim(tab.key, theirs)))
        mirror(ModeDraftText("題", "書き足した", 100L))
        mirror(null)
        assertEquals(theirs.copy(subject = "", comment = "", updatedAtEpochMillis = 100L), store.loadDraft(tab.key))
        mirror(null, complete = true)
        assertEquals("posts/fixed-picture.png", store.loadDraft(tab.key)?.attachmentUri, "and it is not this mode's any more")
    }

    private suspend fun Fixture.restart() {
        store.close()
        store = androidCompatibilityStore(fileSystem, nowMillis = { SingleMode.FIXTURE_NOW_MILLIS }).also { it.initialize() }
    }
}

/** Every combination of the row now, the record, the mode's own draft and the tab: no step touches a row the mode did not write. */
class DraftMirrorStepSweepTest {
    @Test fun withAPictureInTheRow() = sweep(picture = "file")
    @Test fun withNoPictureInTheRow() = sweep(picture = null)

    private fun sweep(picture: String?) {
    val key = "tab"
    val written = ClassicReplyDraft(key, name = "名前", email = "sage", subject = "題", comment = "本文",
        attachmentUri = picture, deleteKey = "k", updatedAtEpochMillis = 100L)
    val record = DraftMirrorRecord(written.mirrorFingerprint(), 100L)

    val rows = listOf(
        "none" to null,
        "as written" to written,
        "same text, another picture" to written.copy(attachmentUri = "other"),
        "another text" to written.copy(comment = "別", updatedAtEpochMillis = 200L),
        "same text, another time" to written.copy(updatedAtEpochMillis = 200L)
    )
    val records = listOf("none" to null, "written" to record, "gone" to DraftMirrorRecord(DraftMirrorRecord.GONE, 100L))
    val locals = listOf(
        "none" to null,
        "blank" to ModeDraftText("", " ", 300L),
        "same, same time" to ModeDraftText("題", "本文", 100L),
        "same text, later" to ModeDraftText("題", "本文", 300L),
        "changed, later" to ModeDraftText("題", "変えた", 300L),
        "changed, earlier" to ModeDraftText("題", "変えた", 50L)
    )

        var cases = 0
        var released = 0
        for ((rowName, row) in rows) for ((recordName, rec) in records) for ((localName, local) in locals) for (tabExists in listOf(true, false)) {
            cases++
            val what = "row=$rowName record=$recordName local=$localName tab=$tabExists"
            val step = classicDraftMirrorStep(key, row, rec, local, tabExists)
            val own = rec != null && row != null && row.mirrorFingerprint() == rec.rowFingerprint
            if (!tabExists) assertTrue(step is DraftMirrorStep.Keep, what)
            if (step is DraftMirrorStep.Remove) assertTrue(own && row?.attachmentUri == null, "$what: removes only its own row, never with a picture")
            if (step is DraftMirrorStep.Release) {
                assertTrue(own, "$what: lets go only of its own row")
                assertEquals(row!!.copy(subject = "", comment = ""), step.row, "$what: only the subject and the body go")
                released++
            }
            if (step is DraftMirrorStep.Write) {
                if (row != null) {
                    assertTrue(own, "$what: writes an existing row only when it is its own")
                    assertEquals(row.copy(subject = step.row.subject, comment = step.row.comment, updatedAtEpochMillis = step.row.updatedAtEpochMillis),
                        step.row, "$what: only the subject, the body and the time change")
                } else if (rec != null && local != null) {
                    assertTrue(local.updatedAtEpochMillis > rec.localUpdatedAtEpochMillis, "$what: a removed row comes back only for a newer draft")
                }
                assertEquals(step.row.mirrorFingerprint(), step.record.rowFingerprint, "$what: the record is what was written")
                if (local == null) fail("$what: nothing to write")
            }
            if (row != null && !own) assertTrue(step is DraftMirrorStep.Keep && step.record == null, "$what: another mode's row drops the record")
        }
        assertEquals(rows.size * records.size * locals.size * 2, cases)
        assertEquals(if (picture == null) 0 else 2, released, "the own row with no draft, and with a blank one")
    }
}
