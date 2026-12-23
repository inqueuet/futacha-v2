package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * In a chosen folder an earlier file goes only while it holds what the replace found there as it began, and only once
 * the new file was read back. Every step of an edit, with a second fault, is in [SaveInterferenceSweepTest].
 */
class FileReplaceProofTest {
    private val old = ByteArray(300) { 1 }
    private val new = ByteArray(500) { 2 }
    private val tree = SaveLocation.TreeUri("content://tree/x")

    /** One run of a replace of `d/kept.zip` holding [old], disturbed by [faults]; the files after the next start. */
    private suspend fun replaceDisturbed(faults: FaultyFileSystem.() -> Unit): Pair<FaultyFileSystem, Result<String>?> {
        val fs = FaultyFileSystem()
        fs.writeBytes(tree, "d/kept.zip", old).getOrThrow()
        fs.resetCounting()
        fs.faults()
        var result: Result<String>? = null
        runUntilDeath { result = fs.writeByteStreamReplacing(tree, "d/kept.zip") { it.write(new) } }
        return fs to result
    }

    /** Another app edits the file while the new content is written: same size or not, its edit stays. */
    @Test
    fun anEditMadeWhileTheNewFileIsWrittenIsKept() = kotlinx.coroutines.test.runTest {
        val path = FaultyFileSystem().anotherAppMakes(tree, "d/kept.zip", old)
        val writing = replaceDisturbed { }.first.log.single { "writeByteStream" in it && ".partial-" in it }.substringBefore(' ').toInt()
        for (edit in listOf(ByteArray(7) { 9 }, ByteArray(old.size) { 9 }, ByteArray(0), old.copyOf(3))) {
            val (fs, result) = replaceDisturbed { editAt = writing; editPath = path; editTo = edit }
            assertTrue(fs.edited)
            assertTrue(result!!.isSuccess, "${edit.size} bytes: ${result.exceptionOrNull()}")
            assertEquals(edit.toList(), fs.snapshot()[path], "an edit of ${edit.size} bytes")
            assertTrue(fs.snapshot().values.any { it == new.toList() }, "the new file goes beside it: ${fs.snapshot().keys}")
        }
    }

    /** A storage that answers "written" and kept nothing, a part or other bytes: the earlier file stays, and it is told. */
    @Test
    fun aStorageThatKeptLessThanItSaidNeverCostsTheEarlierFile() = kotlinx.coroutines.test.runTest {
        val path = FaultyFileSystem().anotherAppMakes(tree, "d/kept.zip", old)
        val writes = replaceDisturbed { }.first.log.filter { writesInPlace(it.substringAfter(' ')) && ".partial-" in it }
        assertTrue(writes.isNotEmpty())
        for (line in writes) for (kind in FaultyFileSystem.Silent.entries) {
            val (fs, result) = replaceDisturbed { silentAt = line.substringBefore(' ').toInt(); silent = kind }
            assertTrue(fs.silentlyCut, "$kind was not made")
            assertTrue(result!!.isFailure, "$kind: told as saved")
            fs.resetCounting()
            fs.finishInterruptedWrites()
            assertEquals(old.toList(), fs.snapshot()[path], "$kind: the earlier file")
            assertTrue(fs.snapshot().keys.none { ".partial-" in it }, "$kind: ${fs.snapshot().keys}")
        }
    }

    /** The fake itself: the edit lands before its step's own work, and a silent write answers done with other content. */
    @Test
    fun theFakeMakesTheEditAndTheSilentWriteItIsAskedFor() = runBlocking {
        val fs = FaultyFileSystem()
        val path = fs.anotherAppMakes(tree, "a.bin", old)
        fs.resetCounting()
        fs.editAt = 1
        fs.editPath = path
        fs.editTo = byteArrayOf(5)
        assertEquals(listOf<Byte>(5), fs.readBytes(tree, "a.bin").getOrThrow().toList())
        assertTrue(fs.edited)
        for (kind in FaultyFileSystem.Silent.entries) {
            fs.resetCounting()
            fs.silentAt = 1
            fs.silent = kind
            assertTrue(fs.writeByteStream(tree, "a.bin") { it.write(new) }.isSuccess, "$kind answers done")
            assertTrue(fs.silentlyCut)
            assertEquals(kind.of(new).toList(), fs.snapshot()[path], "$kind")
            assertTrue(!kind.of(new).contentEquals(new), "$kind changes the content")
        }
    }
}
