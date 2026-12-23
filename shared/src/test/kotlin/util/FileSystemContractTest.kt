package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.ui.futaber.mht.MhtTestFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What every [FileSystem] does, run on the app's own one (a path, and a chosen folder over a documents provider) and on
 * each fake the tests use in its place. A fake that did more than the real one (removed a folder that holds files,
 * swapped a file in a chosen folder, renamed into another folder) let code pass that fails on a device.
 */
internal abstract class FileSystemContractCases {
    /** The file system, with no file under [location] yet. */
    protected abstract val fs: FileSystem
    protected abstract val location: SaveLocation

    /** The path, as the calls without a location take it, of [relative] in the app's own folder. */
    private fun own(relative: String) = "private/contract/$relative"
    private val bytes = ByteArray(300) { it.toByte() }

    @Test fun aFolderThatHoldsAFileIsRemovedOnlyWithItsTree() = runBlocking {
        fs.writeBytes(own("d/a"), bytes).getOrThrow()
        fs.createDirectory(own("d/empty")).getOrThrow()
        assertTrue(fs.delete(own("d")).isFailure, "a folder that holds a file was removed")
        assertContentEquals(bytes, fs.readBytes(own("d/a")).getOrThrow())
        assertTrue(fs.delete(own("d/empty")).isSuccess, "an empty folder")
        assertTrue(!fs.exists(own("d/empty")))
        assertTrue(fs.deleteRecursively(own("d")).isSuccess)
        assertTrue(!fs.exists(own("d/a")) && !fs.exists(own("d")))
        assertTrue(fs.delete(own("d/a")).isSuccess && fs.deleteRecursively(own("d")).isSuccess, "what is not there is removed")
    }

    @Test fun whatIsNotThereIsMissingEmptyAndOfNoSize() = runBlocking {
        assertEquals(false, fs.exists(own("none")))
        assertEquals(0L, fs.getFileSize(own("none")))
        assertEquals(emptyList(), fs.listFiles(own("none")))
        assertTrue(fs.readBytes(own("none")).isFailure)
        assertEquals(false, fs.exists(location, "none"))
        assertEquals(emptyList(), fs.listFiles(location, "none"))
        assertTrue(fs.readBytes(location, "none").isFailure)
        // The same when the folder it would be in is not there: told as "could not tell", an export refused to clear.
        assertEquals(false, fs.exists(location, "no/folder/none"))
        assertEquals(FilePresence.Missing, fs.presence(location, "no/folder/none"))
        assertEquals(0L, fs.getFileSize(location, "no/folder/none"))
        assertEquals(null, fs.fileIdentity(location, "no/folder/none"))
        assertEquals(emptyList(), fs.listFiles(location, "no/folder"))
        assertTrue(fs.readBytes(location, "no/folder/none").isFailure && fs.readString(location, "no/folder/none").isFailure)
        assertTrue(fs.delete(location, "no/folder/none").isSuccess)
        assertTrue(fs.renameIfAbsent(location, "no/folder/none", "no/folder/other").isFailure)
        assertEquals(false, fs.exists(location, "no"), "asking made the folder")
    }

    @Test fun aSwapWorksOnlyWhereItIsSaidToBeSupported() = runBlocking {
        fs.writeNewByteStream(location, "d/new") { it.write(bytes) }.getOrThrow()
        fs.writeNewByteStream(location, "d/old") { it.write(byteArrayOf(1)) }.getOrThrow()
        val swapped = fs.replaceAtomically(location, "d/new", "d/old")
        assertEquals(fs.supportsAtomicReplace(location), swapped.isSuccess, "$swapped")
        if (swapped.isSuccess) {
            assertContentEquals(bytes, fs.readBytes(location, "d/old").getOrThrow())
            assertEquals(false, fs.exists(location, "d/new"))
        } else {
            assertContentEquals(byteArrayOf(1), fs.readBytes(location, "d/old").getOrThrow())
            assertContentEquals(bytes, fs.readBytes(location, "d/new").getOrThrow())
        }
        assertTrue(fs.replaceAtomically(location, "d/none", "d/old").isFailure, "a file that is not there was swapped in")
        assertTrue(fs.exists(location, "d/old"))
    }

    @Test fun aRenameTakesAFreeNameOfItsOwnFolderAndNoOther() = runBlocking {
        fs.writeNewByteStream(location, "d/a") { it.write(bytes) }.getOrThrow()
        fs.writeNewByteStream(location, "d/b") { it.write(byteArrayOf(1)) }.getOrThrow()
        assertEquals(RenameOutcome.Taken, fs.renameIfAbsent(location, "d/a", "d/b").getOrThrow())
        assertContentEquals(byteArrayOf(1), fs.readBytes(location, "d/b").getOrThrow())
        assertTrue(fs.renameIfAbsent(location, "d/a", "e/a").isFailure, "a file was renamed into another folder")
        assertTrue(fs.renameIfAbsent(location, "d/none", "d/c").isFailure, "a file that is not there was renamed")
        assertContentEquals(bytes, fs.readBytes(location, "d/a").getOrThrow())
        assertEquals(RenameOutcome.Renamed("d/c"), fs.renameIfAbsent(location, "d/a", "d/c").getOrThrow())
        assertContentEquals(bytes, fs.readBytes(location, "d/c").getOrThrow())
        assertEquals(setOf("b", "c"), fs.listFiles(location, "d").toSet())
    }

    @Test fun aNewFileIsMadeOnlyUnderAFreeNameAndAFailedOneIsRemoved() = runBlocking {
        assertEquals(true, fs.writeIntoNewFile(location, "d/a") { it.write(bytes) }.getOrThrow())
        var written = false
        assertEquals(false, fs.writeIntoNewFile(location, "d/a") { written = true }.getOrThrow())
        assertEquals(false, written)
        assertContentEquals(bytes, fs.readBytes(location, "d/a").getOrThrow())
        assertTrue(fs.writeIntoNewFile(location, "d/b") { it.write(bytes); throw IOException("full") }.isFailure)
        assertEquals(listOf("a"), fs.listFiles(location, "d"))
    }

    @Test fun aTreeOfALocationIsRemovedWhole() = runBlocking {
        fs.writeNewByteStream(location, "d/e/a") { it.write(bytes) }.getOrThrow()
        fs.writeNewByteStream(location, "d/b") { it.write(bytes) }.getOrThrow()
        assertTrue(fs.delete(location, "d").isSuccess)
        assertEquals(false, fs.exists(location, "d"))
        assertTrue(fs.delete(location, "d").isSuccess, "what is not there is removed")
    }

    /** A write into the file itself is told as failed and leaves at most what was written; a swapped-in one never cuts. */
    @Test fun aWriteOverAFileReplacesItWhole() = runBlocking {
        fs.writeBytes(own("f"), byteArrayOf(1)).getOrThrow()
        fs.writeBytes(own("f"), bytes).getOrThrow()
        assertContentEquals(bytes, fs.readBytes(own("f")).getOrThrow())
        assertTrue(fs.writeByteStream(own("f")) { throw IOException("full") }.isFailure)
        fs.appendBytes(own("g"), byteArrayOf(1)).getOrThrow()
        fs.appendBytes(own("g"), byteArrayOf(2)).getOrThrow()
        assertContentEquals(byteArrayOf(1, 2), fs.readBytes(own("g")).getOrThrow())
        assertEquals(2L, fs.getFileSize(own("g")))
    }
}

internal class FaultyFileSystemOnAPathContractTest : FileSystemContractCases() {
    override val fs = FaultyFileSystem()
    override val location = SaveLocation.Path("/data/saves")
}

internal class FaultyFileSystemOnAChosenFolderContractTest : FileSystemContractCases() {
    override val fs = FaultyFileSystem()
    override val location = SaveLocation.TreeUri("content://tree/x")
}

internal class InMemoryFileSystemContractTest : FileSystemContractCases() {
    override val fs = InMemoryFileSystem()
    override val location = SaveLocation.Path("saves")
}

internal class MhtTestFileSystemContractTest : FileSystemContractCases() {
    override val fs = MhtTestFileSystem()
    override val location = SaveLocation.Path("")
}

internal class JvmFileSystemContractTest : FileSystemContractCases() {
    private val root: File = Files.createTempDirectory("futacha-contract").toFile()
    override val fs = JvmFileSystem(root)
    override val location = SaveLocation.Path("$root/saves")

    @AfterTest fun removeRoot() { root.deleteRecursively() }
}

/** The app's own file system on a path (the device's own calls: AndroidFileSystemInstrumentedTest). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [OsOnTheHost::class])
internal class AndroidFileSystemOnAPathContractTest : FileSystemContractCases() {
    private val root: File = Files.createTempDirectory("futacha-contract-android").toFile()
    override val fs = AndroidFileSystem(ApplicationProvider.getApplicationContext())
    override val location = SaveLocation.Path("$root/saves")

    @AfterTest fun removeRoot() { root.deleteRecursively() }
}

/** The app's own file system on a chosen folder, over a documents provider that keeps real files. */
@RunWith(RobolectricTestRunner::class)
internal class AndroidFileSystemOnAChosenFolderContractTest : FileSystemContractCases() {
    private val top: File = Files.createTempDirectory("futacha-contract-folder").toFile().also { File(it, "root").mkdirs() }
    override val fs = AndroidFileSystem(ApplicationProvider.getApplicationContext())
    override val location = ChosenFolderProviderFailureTest.install(top)

    @AfterTest fun removeTop() { top.deleteRecursively() }
}
