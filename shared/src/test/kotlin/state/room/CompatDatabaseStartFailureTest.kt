package com.valoser.futacha.shared.state.room

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Starting the user's database: a failure while the attempt is being set up is retried; following its status reads no file. */
@RunWith(RobolectricTestRunner::class)
class CompatDatabaseStartFailureTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preRoom = File(context.noBackupFilesDir, "pre-room")
    private val aside = File(context.noBackupFilesDir, "db-aside")

    @AfterTest fun restore() { CompatDatabases.openerForTest = null }

    @Test
    fun anAttemptWhoseSetUpFailsIsToldAsFailedAndTheNextStartOpens() = runBlocking {
        val name = "start-setup-failure.db"
        context.deleteDatabase(name)
        var calls = 0
        CompatDatabases.openerForTest = { ctx, n, force, onSetAside ->
            calls++
            if (calls == 1) error("could not set up the opener")
            CompatDatabaseOpener(ctx, n, null, preRoom, aside, forceHelperForTest = force, onSetAside = onSetAside)
        }
        CompatDatabases.start(context, name)
        val status = CompatDatabases.status(context, name)
        // Before: the status stayed Opening and the attempt stayed in place, so no later start tried again.
        val failed = withTimeout(30_000) { status.first { it !is CompatDatabases.Status.Opening } }
        assertIs<CompatDatabases.Status.Failed>(failed)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000), "the second start opens")
        assertEquals(2, calls)
    }

    @Test
    fun followingTheStatusReadsNoFile() = runBlocking {
        val name = "status-no-disk.db"
        context.deleteDatabase(name)
        assertTrue(CompatDatabases.awaitOpen(context, name, timeoutMillis = 30_000))
        val before = CompatDatabases.identityReadsForTest
        repeat(10) { assertIs<CompatDatabases.Status.Open>(CompatDatabases.status(context, name).value) }
        // Each read was an exists() twice and a stat() under the registry's lock, for every screen that asked.
        assertEquals(before, CompatDatabases.identityReadsForTest)
    }
}
