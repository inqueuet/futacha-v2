package com.valoser.futacha.shared.state.room.compat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * An attempt to open the user's database that was left behind ("もう一度試す" dropped its stopped entry and a newer
 * attempt opened the file) writes nothing about the file when it ends late: the status is the file's, shared by every
 * attempt of it. Each late ending is tried: a stop, a set-aside, an open. And a file that keeps failing is tried again at
 * growing waits, not every second for ever.
 */
@RunWith(RobolectricTestRunner::class)
class CompatDatabaseLeftBehindAttemptTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preRoom = File(context.noBackupFilesDir, "pre-room")
    private val aside = File(context.noBackupFilesDir, "db-aside")

    @AfterTest fun restore() {
        CompatDatabases.openerForTest = null
        BoardStoreChoice.firstOpenWaitMillis = 1_000L
    }

    private enum class LateEnding { Stop, SetAside, Open }

    private fun real(ctx: Context, name: String, force: Boolean, onSetAside: (File) -> Unit) =
        CompatDatabaseOpener(ctx, name, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)

    @Test fun aLeftBehindAttemptThatEndsLateLeavesTheNewerOpenAsItIs() = runBlocking {
        for (ending in LateEnding.entries) {
            val name = "left-behind-${ending.name}.db"
            context.deleteDatabase(name)
            val release = CountDownLatch(1)
            val ended = CountDownLatch(1)
            val calls = AtomicInteger()
            CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
                if (calls.incrementAndGet() == 1) {
                    try {
                        // The first attempt is stopped (the screen offers "もう一度試す"), and ends only after the newer one.
                        onSetAside(File(aside, "first"))
                        check(release.await(30, TimeUnit.SECONDS))
                        when (ending) {
                            LateEnding.Stop -> throw CompatDatabaseStoppedException("late stop", null)
                            LateEnding.SetAside -> {
                                onSetAside(File(aside, "late"))
                                throw CompatDatabaseStoppedException("late set-aside", null)
                            }
                            LateEnding.Open -> real(ctx, n, force, onSetAside)
                        }
                    } finally {
                        ended.countDown()
                    }
                } else {
                    real(ctx, n, force, onSetAside)
                }
            }
            CompatDatabases.start(context, name)
            val status = CompatDatabases.status(context, name)
            withTimeout(30_000) { status.first { it is CompatDatabases.Status.Stopped } }
            CompatDatabases.retry(context, name)
            withTimeout(30_000) { status.first { it is CompatDatabases.Status.Open } }
            release.countDown()
            assertTrue(ended.await(30, TimeUnit.SECONDS))
            delay(300) // the late ending's writes, had it any
            assertIs<CompatDatabases.Status.Open>(status.value, "$ending: the newer open stays")
            assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000), "$ending: a store opens")
        }
    }

    @Test fun aFileThatKeepsFailingIsTriedAgainAtGrowingWaits() = runBlocking {
        val name = "keeps-failing-${System.nanoTime()}.db"
        context.deleteDatabase(name)
        val root = Files.createTempDirectory("futacha-keeps-failing").toFile()
        val tries = AtomicInteger()
        CompatDatabases.openerForTest = { _, _, _, _ -> tries.incrementAndGet(); error("this file cannot be opened now") }
        BoardStoreChoice.firstOpenWaitMillis = 100L
        val compat = AndroidCompatibilityStore(context, JvmFileSystem(root), name)
        try {
            val choosing = async(Dispatchers.Default) { BoardStoreChoice.choose(context, compat, FakePlatformStateStorage(), name) }
            // Waits of 0.1, 0.2, 0.4, 0.8 s: five tries in 1.6 s at most (every 0.1 s, it was about sixteen).
            delay(1_600)
            choosing.cancel()
            withTimeoutOrNull(5_000) { choosing.join() }
            assertTrue(tries.get() in 2..6, "tries: ${tries.get()}")
        } finally {
            compat.closeForTest(); root.deleteRecursively()
        }
    }
}
