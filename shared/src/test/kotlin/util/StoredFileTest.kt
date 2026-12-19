package com.valoser.futacha.shared.util

import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * StoredFile keeps each promise of its comment on API 26 (AtomicFile wrote the first version under the final name and
 * kept `.bak` during a write) and on API 36 (`.new`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class StoredFileTest {
    private lateinit var folder: File
    private lateinit var file: File
    private val earlier = "earlier whole content".encodeToByteArray()
    private val newer = ByteArray(9_000) { (it % 251).toByte() }

    @Before fun setUp() {
        folder = Files.createTempDirectory("stored").toFile()
        file = File(folder, "state.bin")
    }

    @After fun tearDown() {
        storedFileFaultForTest = null
        folder.deleteRecursively()
    }

    private fun read(target: File = file, max: Long = 64_000): StoredRead = readStoredFile(target, max)

    private fun assertContent(expected: ByteArray, read: StoredRead) {
        assertIs<StoredRead.Content>(read, "read: $read")
        assertContentEquals(expected, read.bytes)
    }

    private fun leftovers(dir: File = folder) = dir.listFiles().orEmpty().map { it.name }.filter { it.startsWith("tmp_") }

    @Test fun aReplaceIsReadBackAndAMissingFileIsMissing() {
        assertEquals(StoredRead.Missing, read())
        assertEquals(StoredWrite.Written, replaceStoredFile(file, earlier))
        assertContent(earlier, read())
        assertEquals(StoredWrite.Written, replaceStoredFile(file, newer))
        assertContent(newer, read())
        assertEquals(emptyList(), leftovers())
    }

    /** Every step before the rename fails, with the earlier file in place: it is read whole after, and told apart. */
    @Test fun aFailureAtEveryStepBeforeTheRenameKeepsTheEarlierFile() {
        val steps = listOf(StoredWriteStage.Recovery, StoredWriteStage.Open, StoredWriteStage.Write, StoredWriteStage.Sync, StoredWriteStage.Close, StoredWriteStage.Rename)
        val injected = mutableMapOf<StoredWriteStage, Int>()
        steps.forEach { failing ->
            assertEquals(StoredWrite.Written, replaceStoredFile(file, earlier))
            storedFileFaultForTest = { stage, _ ->
                if (stage == failing) {
                    injected.merge(stage, 1, Int::plus)
                    throw IOException("fault at $stage")
                }
            }
            val written = replaceStoredFile(file, newer)
            storedFileFaultForTest = null
            assertIs<StoredWrite.Failed>(written)
            assertEquals(failing, written.stage)
            assertTrue(written.earlierKept)
            assertContent(earlier, read())
            assertEquals(emptyList(), leftovers(), "no hidden file left after a failure at $failing")
        }
        assertEquals(steps.toSet(), injected.keys, "a fault was made at every step: $injected")
    }

    /** A write that fails part way (1 byte, half, all but one, at a buffer's edge) leaves the earlier file whole. */
    @Test fun aWriteCutPartWayKeepsTheEarlierFile() {
        listOf(1, newer.size / 2, newer.size - 1, 8_192).forEach { part ->
            assertEquals(StoredWrite.Written, replaceStoredFile(file, earlier))
            storedFileFaultForTest = { stage, output ->
                if (stage == StoredWriteStage.Write) {
                    checkNotNull(output).write(newer, 0, part)
                    throw IOException("disk full after $part bytes")
                }
            }
            val written = replaceStoredFile(file, newer)
            storedFileFaultForTest = null
            assertIs<StoredWrite.Failed>(written)
            assertContent(earlier, read())
        }
    }

    @Test fun aFailedFolderSyncIsToldWithTheNewFileNamed() {
        assertEquals(StoredWrite.Written, replaceStoredFile(file, earlier))
        storedFileFaultForTest = { stage, _ -> if (stage == StoredWriteStage.FolderSync) throw IOException("sync") }
        val written = replaceStoredFile(file, newer)
        storedFileFaultForTest = null
        assertIs<StoredWrite.Failed>(written)
        assertEquals(StoredWriteStage.FolderSync, written.stage)
        assertFalse(written.earlierKept, "the new file is named, without the promise that it lasts")
        assertContent(newer, read())
    }

    /** A kill at every step: the folder as it was left reads back the earlier file before the rename, the new after. */
    @Test fun aKillAtEveryStepLeavesTheEarlierOrTheNewFileWhole() {
        StoredWriteStage.entries.forEach { dying ->
            assertEquals(StoredWrite.Written, replaceStoredFile(file, earlier))
            val left = File(folder.parentFile, "${folder.name}-killed-$dying")
            storedFileFaultForTest = { stage, output ->
                if (stage == dying) {
                    // A kill part way through the write leaves part of the bytes in the hidden file.
                    if (stage == StoredWriteStage.Write) checkNotNull(output).write(newer, 0, newer.size / 2)
                    output?.flush()
                    folder.copyRecursively(left, overwrite = true)
                    throw KilledHere()
                }
            }
            val _ = runCatching { replaceStoredFile(file, newer) }
            storedFileFaultForTest = null
            try {
                val expected = if (dying == StoredWriteStage.FolderSync) newer else earlier
                assertContent(expected, read(File(left, file.name)))
            } finally {
                left.deleteRecursively()
            }
        }
    }

    // What android.util.AtomicFile of 276 and before left behind.

    @Test fun aBakAloneIsTheLastWholeVersionAndIsPutBack() {
        File(folder, "state.bin.bak").writeBytes(earlier)
        assertContent(earlier, read())
        assertFalse(File(folder, "state.bin.bak").exists())
        assertContent(earlier, read()) // and stays
    }

    @Test fun aCutFileWithItsBakReadsTheBak() {
        file.writeBytes(newer.copyOf(10))
        File(folder, "state.bin.bak").writeBytes(earlier)
        assertContent(earlier, read())
    }

    /** The framework's own AtomicFile, cut between its rename to `.bak` and the new file's first byte. */
    @Test fun theFrameworksAtomicFileCutBeforeItsFirstByteLosesNothing() {
        // Written whole once.
        val whole = android.util.AtomicFile(file)
        val out = whole.startWrite(); out.write(earlier); whole.finishWrite(out)
        // Cut: the file moved to .bak (API 26-29) or a .new begun (API 30+), nothing more.
        val started = whole.startWrite()
        started.write(newer, 0, 3)
        started.flush()
        // No finishWrite: the process died here.
        assertContent(earlier, read())
        assertFalse(File(folder, "state.bin.new").exists())
    }

    @Test fun anUnfinishedNewIsNeverRead() {
        file.writeBytes(earlier)
        File(folder, "state.bin.new").writeBytes(newer)
        assertContent(earlier, read())
        assertFalse(File(folder, "state.bin.new").exists())
    }

    @Test fun aReplaceTakesUpAStaleBakSoItCanNeverRollTheNewFileBack() {
        file.writeBytes(newer.copyOf(5))
        File(folder, "state.bin.bak").writeBytes(earlier)
        assertEquals(StoredWrite.Written, replaceStoredFile(file, newer))
        assertFalse(File(folder, "state.bin.bak").exists())
        assertContent(newer, read())
    }

    @Test fun aFileTooLargeAndAFileThatCannotBeReadAreToldApartFromMissing() {
        file.writeBytes(ByteArray(101))
        assertEquals(StoredRead.TooLarge, read(max = 100))
        assertContent(ByteArray(100), run { file.writeBytes(ByteArray(100)); read(max = 100) })
        // A folder under the name: the lookup does not fail as "not there".
        file.delete()
        file.mkdirs()
        assertIs<StoredRead.Unreadable>(read())
    }

    @Test fun aBakThatCannotBePutBackIsUnreadableNotMissing() {
        File(folder, "state.bin.bak").writeBytes(earlier)
        storedFileFaultForTest = { stage, _ -> if (stage == StoredWriteStage.Recovery) throw IOException("rename refused") }
        assertIs<StoredRead.Unreadable>(read())
        storedFileFaultForTest = null
        assertContent(earlier, read())
    }

    @Test fun aDeleteTakesTheLeftoversToo() {
        file.writeBytes(earlier)
        File(folder, "state.bin.bak").writeBytes(earlier)
        File(folder, "state.bin.new").writeBytes(earlier)
        assertTrue(deleteStoredFile(file))
        assertEquals(StoredRead.Missing, read())
    }

    private class KilledHere : RuntimeException("killed")
}
