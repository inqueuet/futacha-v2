package com.valoser.futacha.shared.state.room

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.room.compat.FutachaDatabase
import com.valoser.futacha.shared.state.room.compat.runFutachaDatabaseProbe
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-S0 (design 8-1) ported to FutachaDatabase in 12-S1: Room opens, writes and reads in this build (in memory: the
 * probe never makes a file), and the schema JSON of the version the app runs is committed.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDatabaseProbeTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** Room refuses the main thread (the test's thread here), and the app never relaxes that. */
    private fun <T> offMain(block: () -> T): T = java.util.concurrent.Executors.newSingleThreadExecutor().let { pool ->
        try { pool.submit<T> { block() }.get() } finally { pool.shutdown() }
    }

    private fun databaseFiles() = context.getDatabasePath("x").parentFile?.list()?.toSet().orEmpty()

    @Test fun theProbeWritesAndReadsBackInMemoryAndLeavesNoFile() {
        val before = databaseFiles()
        val first = offMain { runFutachaDatabaseProbe(context) }
        val second = offMain { runFutachaDatabaseProbe(context) }
        assertTrue(first.startsWith("room-probe ok impl=FutachaDatabase_Impl version=${FutachaDatabase.VERSION} tables=21"), first)
        assertTrue(second.startsWith("room-probe ok impl=FutachaDatabase_Impl "), second)
        assertEquals(before, databaseFiles())
    }

    @Test fun theSchemaJsonOfTheCurrentVersionIsCommitted() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val json = File(root, "shared/schemas/com.valoser.futacha.shared.state.room.compat.FutachaDatabase/${FutachaDatabase.VERSION}.json")
        assertTrue(json.isFile, "missing $json")
        assertEquals(true, json.readText().contains("\"tableName\": \"compat_tab\""))
    }
}
