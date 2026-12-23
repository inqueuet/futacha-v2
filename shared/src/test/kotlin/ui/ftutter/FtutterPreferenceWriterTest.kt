package com.valoser.futacha.shared.ui.ftutter

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList

/** 監査M2：続けて押した変更が、遅れて届く古い値で上書きされない。 */
class FtutterPreferenceWriterTest {
    private class SlowStore {
        val values = mutableMapOf<String, String>()
        suspend fun load(key: String): String? { delay(10); return values[key] }
        suspend fun save(key: String, value: String) { delay(30); values[key] = value }
    }

    /** 書き込みが全部終わるまで待つ。 */
    private fun SlowStore.writing(block: CoroutineScope.(FtutterPreferenceWriter) -> Unit) = runBlocking {
        coroutineScope { block(FtutterPreferenceWriter(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), ::load, ::save) { _, e -> throw e }) }
    }

    @Test
    fun twoQuickUnhidesBothCount() {
        // Thread addresses: the hidden list keeps only those (a row of anything else is not a thread).
        val (a, b, c) = listOf(1, 2, 3).map { "https://may.2chan.net/b/res/10000$it.htm" }
        val store = SlowStore()
        store.values[FtutterKeys.HIDDEN_THREADS] = encodeFtutterList(listOf(a, b, c))
        store.writing { writer ->
            writer.edit(FtutterKeys.HIDDEN_THREADS) { com.valoser.futacha.shared.classic.StoredRewrite.from(readFtutterHiddenThreads(it), encodeFtutterList(parseFtutterHiddenThreads(it) - a)) }
            writer.edit(FtutterKeys.HIDDEN_THREADS) { com.valoser.futacha.shared.classic.StoredRewrite.from(readFtutterHiddenThreads(it), encodeFtutterList(parseFtutterHiddenThreads(it) - b)) }
        }
        assertEquals(listOf(c), parseFtutterHiddenThreads(store.values[FtutterKeys.HIDDEN_THREADS]))
    }

    @Test
    fun countsAddUpAndAnEditSeesAnEarlierSave() {
        val store = SlowStore()
        store.writing { writer ->
            writer.save(FtutterKeys.STATS_OPENED, "5")
            repeat(3) { writer.edit(FtutterKeys.STATS_OPENED) { com.valoser.futacha.shared.classic.StoredRewrite.replacing(ftutterIncrementedCount(it)) } }
        }
        assertEquals("8", store.values[FtutterKeys.STATS_OPENED])
    }

    /**
     * Every write answers how it went: a failed store is Failed (and told through onFailure, which only logged before, so
     * 「追加しました」 was shown for a change never stored), a null transform Unchanged, and a write Written.
     */
    @Test
    fun everyWriteAnswersWhetherItWasWritten() = runBlocking<Unit> {
        val failures = mutableListOf<String>()
        val answers = mutableListOf<Pair<String, FtutterStoredWrite>>()
        val values = mutableMapOf<String, String>()
        coroutineScope {
            val writer = FtutterPreferenceWriter(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), { values[it] }, { key, value ->
                if (key == "broken") throw java.io.IOException("disk full") else values[key] = value
            }) { key, _ -> failures += key }
            writer.save("ok", "1") { answers += "save ok" to it }
            writer.save("broken", "1") { answers += "save broken" to it }
            writer.edit("ok", { answers += "edit ok" to it }) { com.valoser.futacha.shared.classic.StoredRewrite.replacing("2") }
            writer.edit("ok", { answers += "edit nothing" to it }) { null }
            writer.edit("broken", { answers += "edit broken" to it }) { com.valoser.futacha.shared.classic.StoredRewrite.replacing("2") }
        }
        assertEquals(listOf("save ok" to FtutterStoredWrite.Written, "save broken" to FtutterStoredWrite.Failed,
            "edit ok" to FtutterStoredWrite.Written, "edit nothing" to FtutterStoredWrite.Unchanged,
            "edit broken" to FtutterStoredWrite.Failed), answers)
        assertEquals(listOf("broken", "broken"), failures)
        assertEquals("2", values["ok"])
    }

    /** 再監査M5：モードを切り替えて書き込み口のスコープが取り消されても、離れる時に頼んだ書き込みは最後まで行う。 */
    @Test
    fun aWriteAskedJustBeforeTheModeClosesStillLands() = runBlocking<Unit> {
        val store = SlowStore()
        store.values[FtutterKeys.STATS_OPENED] = "1"
        val host = kotlinx.coroutines.Job()
        val writer = FtutterPreferenceWriter(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(CoroutineScope(host)), store::load, store::save) { _, e -> throw e }
        writer.save(FtutterKeys.READ_COUNTS, "read")
        writer.edit(FtutterKeys.STATS_OPENED) { com.valoser.futacha.shared.classic.StoredRewrite.replacing(ftutterIncrementedCount(it)) }
        host.cancel()
        host.join()
        assertEquals("read", store.values[FtutterKeys.READ_COUNTS])
        assertEquals("2", store.values[FtutterKeys.STATS_OPENED])
    }

    @Test
    fun aNullResultWritesNothing() {
        val store = SlowStore()
        store.writing { writer -> writer.edit("k") { null } }
        assertEquals(null, store.values["k"])
    }

    @Test
    fun aBrokenCountStartsAgainFromZero() {
        assertEquals("1", ftutterIncrementedCount(null))
        assertEquals("1", ftutterIncrementedCount("x"))
        assertEquals("1", ftutterIncrementedCount("-3"))
        assertEquals(Int.MAX_VALUE.toString(), ftutterIncrementedCount(Int.MAX_VALUE.toString()))
    }

    @Test
    fun ngEditsApplyToTheStoredList() {
        val a = FtutterNgRule("a", FtutterNgType.WORD.stored)
        val b = FtutterNgRule("b", FtutterNgType.WORD.stored)
        val c = FtutterNgRule("c", FtutterNgType.WORD.stored)
        val x = a.copy(text = "x")
        // 画面に出ている一覧は [a, b] のままでも、保存は [a, b, c] になっている。
        assertEquals(listOf(b, c), ftutterNgWithout(listOf(a, b, c), a))
        assertEquals(listOf(x, c, a), ftutterNgReplaced(listOf(a, c, a), a, x))
        // 他で消されたルールの削除・編集は、何も変えない。
        assertEquals(listOf(c), ftutterNgWithout(listOf(c), a))
        assertEquals(listOf(c), ftutterNgReplaced(listOf(c), a, x))
    }

    /** Re-audit L28: an import waits its turn and merges the read counts with one written just before it. */
    @Test
    fun anImportMergesTheReadCountsWrittenJustBefore() = runBlocking<Unit> {
        val store = SlowStore()
        val a = "https://may.2chan.net/b/res/1.htm"
        val b = "https://may.2chan.net/b/res/2.htm"
        val writer = FtutterPreferenceWriter(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(CoroutineScope(coroutineContext)), store::load, store::save) { _, e -> throw e }
        // A read count is being written when the import (planned before it) comes.
        writer.save(FtutterKeys.READ_COUNTS, encodeFtutterReadCounts(mapOf(b to 9)))
        val planned = mapOf(a to 3)
        writer.editAllNow(mapOf(FtutterKeys.READ_COUNTS to { stored: String? -> com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(ftutterMergeImportedReadCounts(planned, stored, emptySet()), "test") })) { values ->
            values.forEach { (k, v) -> store.save(k, v) }
        }
        assertEquals(mapOf(a to 3, b to 9), parseFtutterReadCounts(store.values[FtutterKeys.READ_COUNTS]))
    }

    /** External review 12-07: an imported thread read further while the import was confirmed keeps the larger count. */
    @Test
    fun anImportedThreadReadFurtherKeepsTheLargerCount() {
        val a = "https://may.2chan.net/b/res/1.htm"
        val b = "https://may.2chan.net/b/res/2.htm"
        val planned = mapOf(a to 3, b to 8)
        val stored = encodeFtutterReadCounts(mapOf(a to 12, b to 5))
        assertEquals(mapOf(a to 12, b to 8), parseFtutterReadCounts(ftutterMergeImportedReadCounts(planned, stored, emptySet())))
        // Nothing stored: the plan's counts.
        assertEquals(mapOf(a to 3, b to 8), parseFtutterReadCounts(ftutterMergeImportedReadCounts(planned, null, emptySet())))
    }

    /** The reading place was reset after the file was looked at: only a count of the file itself is written over that. */
    @Test
    fun aCountResetWhileTheImportWasConfirmedDoesNotComeBack() {
        val a = "https://may.2chan.net/b/res/1.htm"
        val b = "https://may.2chan.net/b/res/2.htm"
        assertEquals(mapOf(b to 4), parseFtutterReadCounts(ftutterMergeImportedReadCounts(mapOf(b to 4), encodeFtutterReadCounts(emptyMap()), setOf(a, b))))
    }
}
