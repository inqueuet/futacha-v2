package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The statement log names each store after the test that made it, and a store it cannot name fails in every run, not
 * only in the gate's record runs: one made in a @Before passed every everyday run and failed only in the gate. The
 * tests the record runs leave out (the build's list) need no name.
 */
@RunWith(RobolectricTestRunner::class)
class CompatSqlLogNamingTest {
    @Test fun aStoreMadeWhereNoTestMethodIsOnTheStackFailsInEveryRun() {
        val root = Files.createTempDirectory("sql-log-naming").toFile()
        val failure = madeOnAThreadOfItsOwn(root)
        root.deleteRecursively()
        assertTrue(failure is IllegalStateException, "made outside a test method: $failure")
        assertTrue(failure!!.message.orEmpty().startsWith("No test method in the stack"), failure!!.message)
    }

    /** A helper of this class on a thread of its own: no test method is on that stack, as none is in a @Before's. */
    private fun madeOnAThreadOfItsOwn(root: java.io.File): Throwable? {
        var failure: Throwable? = null
        thread { failure = runCatching { androidCompatibilityStore(JvmFileSystem(root)).close() }.exceptionOrNull() }.join()
        return failure
    }

    @Test fun onlyTheTestsTheBuildLeavesOutOfTheLogNeedNoName() {
        val patterns = listOf("com.valoser.futacha.shared.ui.screenshot.*", "a.B")
        assertTrue(CompatSqlLogForTest.isOutsideTheLog("com.valoser.futacha.shared.ui.screenshot.ToshiakiScreenshotTest", patterns))
        assertTrue(CompatSqlLogForTest.isOutsideTheLog("a.B", patterns))
        assertTrue(!CompatSqlLogForTest.isOutsideTheLog("a.BC", patterns))
        assertTrue(!CompatSqlLogForTest.isOutsideTheLog("com.valoser.futacha.shared.ui.ftutter.FtutterWatcherDeleteFailureTest", patterns))
        // The build gives every unit run its list; without it, every store would need a name.
        assertTrue(System.getProperty("futacha.compatSqlLogOutside").orEmpty().contains("ui.screenshot.*"))
    }

    @Test fun aStoreMadeInATestMethodIsNamed() {
        val root = Files.createTempDirectory("sql-log-naming").toFile()
        val made = runCatching { androidCompatibilityStore(JvmFileSystem(root)).close() }
        root.deleteRecursively()
        assertEquals(null, made.exceptionOrNull())
    }
}
