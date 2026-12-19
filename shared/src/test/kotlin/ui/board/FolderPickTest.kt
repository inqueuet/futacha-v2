package com.valoser.futacha.shared.ui.board

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.GrantSystem
import com.valoser.futacha.shared.util.PersistedGrants
import com.valoser.futacha.shared.util.okResultData
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiFolderBackupPurpose

/**
 * A picked folder: only an answer that said RESULT_OK is an answer; only a tree is a folder; its grant is kept only when
 * the folder could be written and the pick is still wanted, and the write check is bounded from its call.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FolderPickTest {
    private class FakeSystem(heldBefore: Boolean = false) : GrantSystem {
        val held = HashSet<String>().also { if (heldBefore) it += URI }
        var calls = 0
        override fun heldFlags(uri: String): Int { calls++; return if (uri in held) FOLDER_GRANT_FLAGS else 0 }
        override fun take(uri: String, flags: Int) { calls++; held += uri }
        override fun release(uri: String, flags: Int) { calls++; held -= uri }
    }

    /** Every result code with and without data: a cancel that carries a readable URI is no answer. */
    @Test
    fun onlyAnAnswerThatSaidOkIsAnAnswer() {
        val codes = listOf(Activity.RESULT_OK, Activity.RESULT_CANCELED, Activity.RESULT_FIRST_USER, 2, -2)
        val data = listOf(null, Intent(), Intent().setData(Uri.parse(URI)))
        for (code in codes) for (intent in data) {
            val answer = okResultData(code, intent)
            if (code == Activity.RESULT_OK) assertSame(intent, answer, "$code") else assertNull(answer, "$code with $intent")
        }
    }

    private fun accept(
        system: FakeSystem,
        isTree: Boolean = true,
        use: FolderUse = FolderUse.SETTING,
        probe: Boolean? = true,
        wanted: List<Boolean> = listOf(true, true),
        recorded: MutableList<SaveLocation> = ArrayList(),
        probed: AtomicBoolean = AtomicBoolean(),
    ): FolderPick = runBlocking {
        val asks = wanted.iterator()
        acceptPickedFolder(URI, isTree, use, PersistedGrants(), system,
            probe = { probed.set(true); probe },
            stillWanted = { asks.next() },
            record = { recorded += it })
    }

    @Test
    fun aDocumentIsNoFolderAndNothingIsTakenOrWritten() {
        for (use in FolderUse.entries) {
            val system = FakeSystem()
            val probed = AtomicBoolean()
            assertEquals(FolderPick.NotAFolder, accept(system, isTree = false, use = use, probed = probed), "$use")
            assertEquals(0, system.calls)
            assertFalse(probed.get())
        }
        assertEquals("選択した物はフォルダではありません。フォルダを選択してください。", folderPickMessage(FolderPick.NotAFolder))
    }

    /** Each way a pick ends, held before or not: kept only when accepted or held before; recorded only when accepted. */
    @Test
    fun theGrantIsKeptOnlyForAnAcceptedFolderOrOneHeldBefore() {
        data class Case(val probe: Boolean?, val wanted: List<Boolean>, val expected: FolderPick)
        val location = SaveLocation.TreeUri(URI)
        val cases = listOf(
            Case(true, listOf(true, true), FolderPick.Accepted(location)),
            Case(false, listOf(true), FolderPick.CannotWrite),
            Case(null, listOf(true), FolderPick.NotAnswering),
            Case(true, listOf(true, false), FolderPick.Dropped),
            Case(true, listOf(false), FolderPick.Dropped),
        )
        for (heldBefore in listOf(false, true)) for (case in cases) {
            val system = FakeSystem(heldBefore)
            val recorded = ArrayList<SaveLocation>()
            assertEquals(case.expected, accept(system, probe = case.probe, wanted = case.wanted, recorded = recorded), "$case")
            val accepted = case.expected is FolderPick.Accepted
            assertEquals(heldBefore || accepted, URI in system.held, "held before $heldBefore, $case")
            assertEquals(if (accepted) listOf(location) else emptyList(), recorded, "$case")
        }
    }

    /**
     * A folder used once, for every write check answer and every order of "still wanted", with the same folder's grant
     * held before (another setting uses it) or not: the persisted grants are the same after the pick as before it (not
     * even read), a folder only read is never written to (no probe file is made or removed), and what the pick was for
     * runs only when it is accepted.
     */
    @Test
    fun aFolderUsedOnceKeepsNoGrantAndOneOnlyReadIsNeverWritten() {
        val location = SaveLocation.TreeUri(URI)
        val answers = listOf<Boolean?>(true, false, null)
        val wanteds = listOf(listOf(true, true), listOf(true, false), listOf(false))
        var accepted = 0
        for (use in listOf(FolderUse.READ_ONCE, FolderUse.WRITE_ONCE)) for (heldBefore in listOf(false, true))
            for (probe in answers) for (wanted in wanteds) {
                val system = FakeSystem(heldBefore)
                val probed = AtomicBoolean()
                val recorded = ArrayList<SaveLocation>()
                val what = "$use held before $heldBefore probe $probe wanted $wanted"
                val pick = accept(system, use = use, probe = probe, wanted = wanted, recorded = recorded, probed = probed)
                val expected = when {
                    !wanted[0] -> FolderPick.Dropped
                    use == FolderUse.WRITE_ONCE && probe == false -> FolderPick.CannotWrite
                    use == FolderUse.WRITE_ONCE && probe == null -> FolderPick.NotAnswering
                    !wanted[1] -> FolderPick.Dropped
                    else -> FolderPick.Accepted(location)
                }
                assertEquals(expected, pick, what)
                assertEquals(0, system.calls, "the grants are not touched: $what")
                assertEquals(heldBefore, URI in system.held, what)
                assertEquals(use == FolderUse.WRITE_ONCE && wanted[0], probed.get(), "write check: $what")
                assertEquals(if (pick is FolderPick.Accepted) listOf(location) else emptyList(), recorded, what)
                if (pick is FolderPick.Accepted) accepted++
            }
        assertEquals(2 * 3 + 2 * 1, accepted, "a read once is accepted whatever the check would say; a write once only when it wrote")
    }

    /** The old app's backup folder is only read, a backup saved once is only written, and an unknown purpose reads. */
    @Test
    fun theBackupFolderIsUsedOnceForWhatItWasOpenedFor() {
        assertEquals(FolderUse.READ_ONCE, ToshiakiFolderBackupPurpose.LEGACY.use)
        assertEquals(FolderUse.WRITE_ONCE, ToshiakiFolderBackupPurpose.SAVE_SETTINGS.use)
        assertEquals(FolderUse.WRITE_ONCE, ToshiakiFolderBackupPurpose.SAVE_NG.use)
        assertTrue(ToshiakiFolderBackupPurpose.entries.none { it.use == FolderUse.SETTING })
    }

    /** A folder app that never answers: the caller is free at the limit, and the probe it makes late is still removed. */
    @Test
    fun theWriteCheckIsBoundedFromItsCallAndItsLateProbeIsRemoved() {
        val answer = CountDownLatch(1)
        val removed = CountDownLatch(1)
        // Answers after 3 s whatever happens, so a check with no limit ends (and fails on the time) instead of hanging.
        val safety = Thread { runCatching { Thread.sleep(3_000) }; answer.countDown() }.apply { isDaemon = true; start() }
        val began = System.nanoTime()
        val result = runBlocking {
            boundedFolderProbe(waitMillis = 300) {
                try {
                    answer.await()
                    true
                } finally {
                    removed.countDown()
                }
            }
        }
        val tookMillis = (System.nanoTime() - began) / 1_000_000
        assertNull(result)
        assertTrue(tookMillis in 300..2_000, "waited $tookMillis ms")
        assertEquals(1L, removed.count, "the check is still running")
        answer.countDown()
        assertTrue(removed.await(5, TimeUnit.SECONDS), "the late probe is removed")
        safety.interrupt()
    }

    @Test
    fun aCheckThatThrowsIsCannotWrite() {
        assertEquals(false, runBlocking { boundedFolderProbe { throw SecurityException("refused") } })
    }

    private companion object {
        const val URI = "content://com.android.externalstorage.documents/tree/primary%3ASaved"
    }
}
