package com.valoser.futacha.shared.util

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What [CopiedFile] keeps (its notes), each tried on its own and then every step of a write against a fault and a kill. */
class CopiedFileTest {
    private val path = "private/kept.json"

    private fun file(fs: FileSystem, maxBytes: Long = 64) = CopiedFile(
        fs, path, maxBytes, "CopiedFileTest",
        decode = { text ->
            when {
                text.startsWith("v:") -> CopiedDecode.Ok(text.removePrefix("v:"))
                text.startsWith("newer:") -> CopiedDecode.Newer(2)
                else -> CopiedDecode.Bad
            }
        },
        encode = { "v:$it" },
    )

    private suspend fun FileSystem.text(at: String) = readString(at).getOrThrow()

    /** The cookie file kept the content from before each write as its backup: a damaged primary then brought it back. */
    @Test fun aDamagedPrimaryNeverBringsBackAValueOlderThanTheLastWrite() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        val kept = file(fs)
        assertIs<CopiedRead.Missing>(kept.read().getOrThrow())
        kept.write("with the cookie").getOrThrow()
        kept.write("deleted").getOrThrow()
        assertEquals("v:deleted", fs.text("$path.backup"))
        fs.writeString(path, "").getOrThrow()
        val read = assertIs<CopiedRead.Read<String>>(file(fs).read().getOrThrow())
        assertEquals("deleted", read.value)
        assertTrue(read.fromBackup)
    }

    @Test fun aReadThatFailedIsNotEmptyAndNothingIsWrittenUntilOneSucceeds() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        file(fs).apply { read().getOrThrow(); write("held").getOrThrow() }
        var failReads = true
        val flaky = object : FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                if (failReads) Result.failure(java.io.IOException("storage busy")) else fs.readByteStream(path, block)
        }
        val kept = file(flaky)
        assertTrue(kept.read().isFailure)
        failReads = false
        assertTrue(kept.write("built without the file").isFailure, "no write before a read succeeded")
        assertEquals("v:held", fs.text(path))
        assertEquals("held", assertIs<CopiedRead.Read<String>>(kept.read().getOrThrow()).value)
        kept.write("next").getOrThrow()
        assertEquals("v:next", fs.text(path))
    }

    /** A look-up that says "not there" while the file is (a blind provider) does not make it read as missing. */
    @Test fun aWrongNotThereIsNotMissing() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        file(fs).apply { read().getOrThrow(); write("held").getOrThrow() }
        fs.blindLookups = true
        assertEquals("held", assertIs<CopiedRead.Read<String>>(file(fs).read().getOrThrow()).value)
        fs.writeString(path, "").getOrThrow()
        assertEquals("held", assertIs<CopiedRead.Read<String>>(file(fs).read().getOrThrow()).value, "and the backup too")
    }

    /** A good primary is the one read: the backup is read only when the primary cannot be used (as the old code did). */
    @Test fun aGoodPrimaryIsTheOnlyRead() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        file(fs).apply { read().getOrThrow(); write("held").getOrThrow() }
        val reads = ArrayList<String>()
        val counting = object : FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> {
                reads += path
                return fs.readByteStream(path, block)
            }
        }
        file(counting).read().getOrThrow()
        assertEquals(listOf(path), reads)
    }

    @Test fun damagedCopiesAreSetAsideBeforeAnythingIsWritten() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        fs.writeString(path, "damaged").getOrThrow()
        fs.writeString("$path.backup", "damaged too").getOrThrow()
        val kept = file(fs)
        assertIs<CopiedRead.SetAside>(kept.read().getOrThrow())
        assertEquals("damaged", fs.text("$path.unreadable"))
        assertEquals("damaged too", fs.text("$path.unreadable.2"))
        assertFalse(fs.exists(path))
        kept.write("fresh").getOrThrow()
        assertEquals("damaged", fs.text("$path.unreadable"), "never written over")
    }

    /** An older backup must not replace a newer version's primary. */
    @Test fun aNewerVersionIsKeptAsideAndItsOlderBackupIsNotUsed() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        fs.writeString(path, "newer:2").getOrThrow()
        fs.writeString("$path.backup", "v:older").getOrThrow()
        assertIs<CopiedRead.SetAside>(file(fs).read().getOrThrow())
        assertEquals("newer:2", fs.text("$path.unreadable"))
    }

    @Test fun aWriteIsNeverLargerThanARead() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        val kept = file(fs, maxBytes = 10)
        kept.read().getOrThrow()
        assertTrue(kept.fits("12345678"))
        assertFalse(kept.fits("123456789"))
        assertIs<CopiedFileTooLargeException>(kept.write("123456789").exceptionOrNull())
        assertFalse(fs.exists(path))
        fs.writeString(path, "v:" + "x".repeat(20)).getOrThrow()
        assertIs<CopiedRead.SetAside>(file(fs, maxBytes = 10).read().getOrThrow(), "a file over the limit is set aside")
    }

    @Test fun setAsideCopiesAreCapped() = runBlocking<Unit> {
        val fs = FaultyFileSystem()
        repeat(CopiedFile.MAX_SET_ASIDE) { fs.writeString("$path.unreadable" + if (it == 0) "" else ".${it + 1}", "old").getOrThrow() }
        fs.writeString(path, "damaged").getOrThrow()
        assertTrue(file(fs).read().isFailure)
        assertEquals("damaged", fs.text(path), "kept where it is")
    }

    /**
     * Every step of a write, failed or killed, with the old value in place, then either copy damaged: the read is the
     * old value or the new one, never older and never nothing; after a write that said it succeeded, the new one.
     */
    @Test fun everyStepOfAWriteAgainstAFaultAndAKillThenADamagedCopy() = runBlocking<Unit> {
        var faults = 0
        var kills = 0
        for (form in listOf("fail", "kill")) for (step in 1..12) for (damage in listOf(null, path, "$path.backup")) {
            val fs = FaultyFileSystem()
            file(fs).apply { read().getOrThrow(); write("old").getOrThrow() }
            val kept = file(fs)
            kept.read().getOrThrow()
            fs.resetCounting(failAt = step.takeIf { form == "fail" })
            if (form == "kill") fs.dieAt = step
            val written = runCatching { kept.write("new").getOrThrow() }.isSuccess
            if (fs.failed != null) faults++
            if (fs.dead) kills++
            fs.restart()
            damage?.let { fs.writeString(it, "").getOrThrow() }
            val read = file(fs).read().getOrThrow()
            val value = assertIs<CopiedRead.Read<String>>(read, "$form at $step, damaged $damage").value
            assertTrue(value == "old" || value == "new", "$form at $step, damaged $damage: $value")
            if (written && fs.failed == null) assertEquals("new", value, "$form at $step, damaged $damage")
        }
        assertTrue(faults > 0 && kills > 0, "faults $faults, kills $kills")
    }
}
