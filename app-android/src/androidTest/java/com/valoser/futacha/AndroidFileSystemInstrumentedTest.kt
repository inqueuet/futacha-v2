package com.valoser.futacha

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.RenameOutcome
import com.valoser.futacha.shared.util.AndroidFileSystem
import com.valoser.futacha.shared.util.createFileSystem
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidFileSystemInstrumentedTest {
    private lateinit var fileSystem: FileSystem
    private lateinit var privateBasePath: String

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fileSystem = createFileSystem(context)
        privateBasePath = "private/android_fs_test_${System.currentTimeMillis()}"
    }

    @After
    fun tearDown() {
        runBlocking {
            fileSystem.deleteRecursively(privateBasePath)
        }
    }

    @Test
    fun resolveAbsolutePath_routesAutoSaveToPrivateAppStorage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolved = fileSystem.resolveAbsolutePath("$AUTO_SAVE_DIRECTORY/thread/index.json")

        assertTrue(resolved.startsWith(File(context.filesDir, "futacha").absolutePath))
        assertTrue(resolved.contains("$AUTO_SAVE_DIRECTORY/thread/index.json"))
    }

    @Test
    fun resolveAbsolutePath_routesDocumentsAliasToSavedThreadsFolder() {
        val resolved = fileSystem.resolveAbsolutePath("Documents")

        assertTrue(resolved.endsWith("/futacha/$MANUAL_SAVE_DIRECTORY"))
    }

    @Test
    fun defaultExternalStorageIsAppScopedAndDeclaresNoLegacyPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val requestedPermissions = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        ).requestedPermissions.orEmpty().toSet()
        val appScopedDocuments = checkNotNull(
            context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
        ).absolutePath

        assertFalse(Manifest.permission.READ_EXTERNAL_STORAGE in requestedPermissions)
        assertFalse(Manifest.permission.WRITE_EXTERNAL_STORAGE in requestedPermissions)
        assertTrue(fileSystem.resolveAbsolutePath("Documents").startsWith(appScopedDocuments))
        assertTrue(fileSystem.resolveAbsolutePath("Download").startsWith(
            checkNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)).absolutePath
        ))
    }

    @Test
    fun resolveAbsolutePath_onlyCallsExternalStorageForAnExternalAlias() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val countingContext = CountingExternalFilesContext(baseContext)
        val countingFileSystem = AndroidFileSystem(countingContext)

        countingFileSystem.resolveAbsolutePath("/already/absolute.json")
        countingFileSystem.resolveAbsolutePath("private/history_store/manifest.json")
        countingFileSystem.resolveAbsolutePath("$AUTO_SAVE_DIRECTORY/thread/index.json")
        assertEquals(0, countingContext.externalFilesDirCallCount)

        countingFileSystem.resolveAbsolutePath("Documents")
        assertEquals(1, countingContext.externalFilesDirCallCount)
    }

    @Test
    fun streamsSavedMediaFromPathAndFileProviderUriWithoutLoadingItWhole() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = "$privateBasePath/source.webm"
        val payload = ByteArray(200_003) { (it % 251).toByte() }
        fileSystem.writeBytes(source, payload).getOrThrow()
        val absolute = fileSystem.resolveAbsolutePath(source)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(absolute))
        listOf(absolute, uri.toString()).forEachIndexed { index, path ->
            val target = "$privateBasePath/copy$index.webm"
            fileSystem.readByteStream(path) { input ->
                fileSystem.writeByteStream(target) { output ->
                    val buffer = ByteArray(1023)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }.getOrThrow()
            }.getOrThrow()
            org.junit.Assert.assertArrayEquals(payload, fileSystem.readBytes(target).getOrThrow())
        }
    }

    @Test
    fun saveLocationPath_roundTripsWriteReadAndDelete() {
        val base = SaveLocation.Path(privateBasePath)

        runBlocking {
            fileSystem.createDirectory(base).getOrThrow()
            fileSystem.writeString(base, "nested/thread.txt", "hello android").getOrThrow()

            assertTrue(fileSystem.exists(base, "nested/thread.txt"))
            assertEquals("hello android", fileSystem.readString(base, "nested/thread.txt").getOrThrow())

            fileSystem.delete(base, "nested/thread.txt").getOrThrow()
            assertFalse(fileSystem.exists(base, "nested/thread.txt"))
        }
    }

    /** The device's own rename, link and stat: the unit tests of the file system stand on the host's (OsOnTheHost). */
    @Test
    fun aSwapReplacesAndARenameNeverDoes() = runBlocking {
        val base = SaveLocation.Path(privateBasePath)
        suspend fun read(name: String) = fileSystem.readBytes(base, "d/$name").getOrThrow().toList()
        for (name in listOf("a", "b", "c")) {
            assertTrue(fileSystem.writeIntoNewFile(base, "d/$name") { it.write(name.encodeToByteArray()) }.getOrThrow())
        }
        fileSystem.replaceAtomically(base, "d/a", "d/b").getOrThrow()
        assertEquals("a".encodeToByteArray().toList(), read("b"))
        assertFalse(fileSystem.exists(base, "d/a"))

        assertEquals(RenameOutcome.Taken, fileSystem.renameIfAbsent(base, "d/b", "d/c").getOrThrow())
        assertEquals("c".encodeToByteArray().toList(), read("c"))
        val who = fileSystem.fileIdentity(base, "d/b")
        assertEquals(RenameOutcome.Renamed("d/e"), fileSystem.renameIfAbsent(base, "d/b", "d/e").getOrThrow())
        assertEquals("the same file under its new name", who, fileSystem.fileIdentity(base, "d/e"))
        assertTrue(who != null && who != fileSystem.fileIdentity(base, "d/c"))
        assertEquals(listOf("c", "e"), fileSystem.listFiles(base, "d").sorted())
    }
}

private class CountingExternalFilesContext(base: Context) : ContextWrapper(base) {
    var externalFilesDirCallCount: Int = 0
        private set

    /** The file system keeps the application's context: it is this one, or nothing would be counted. */
    override fun getApplicationContext(): Context = this

    override fun getExternalFilesDir(type: String?): File? {
        externalFilesDirCallCount += 1
        return super.getExternalFilesDir(type)
    }
}
