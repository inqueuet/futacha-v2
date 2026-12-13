package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A listing that fails throws; it is never an empty folder (an empty list rebuilt the history from nothing over the one
 * there). A folder or file that is not there still answers empty or 0.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemFailedLookupTest {
    @Test
    fun aFolderThatCannotBeListedThrowsAndAMissingOneIsEmpty() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-failed-lookup").toFile()
        val locked = File(root, "locked").apply { mkdirs(); File(this, "kept.json").writeText("{}") }
        try {
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            assertEquals(listOf("kept.json"), fileSystem.listFiles(locked.absolutePath))
            check(locked.setReadable(false, false)) { "the folder could be made unreadable" }
            if (locked.list() != null) return@runBlocking // a user that reads anyway (root): nothing to check
            assertFailsWith<java.io.IOException> { fileSystem.listFiles(locked.absolutePath) }
            assertFailsWith<java.io.IOException> { fileSystem.listFiles(SaveLocation.Path(root.absolutePath), "locked") }
            assertEquals(emptyList(), fileSystem.listFiles(File(root, "missing").absolutePath))
            assertEquals(0L, fileSystem.getFileSize(File(root, "missing.bin").absolutePath))
        } finally {
            locked.setReadable(true, false)
            root.deleteRecursively()
        }
    }
}
