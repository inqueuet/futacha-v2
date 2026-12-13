@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.valoser.futacha.shared.ui.futaber.rememberFutaberFileExporter
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A15 (owner 2026-12-09): ふたばー風's copy to the document picker survives the activity being made again. */
class FutaberFileExporterInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val launches = CopyOnWriteArrayList<Int>()
    private val registry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launches += requestCode
        }
    }
    private val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
    private val files = mutableListOf<File>()

    @After fun cleanup() { files.forEach { it.delete() } }

    private fun file(name: String) = File(rule.activity.cacheDir, name).also { files += it; it.delete() }

    private fun exportAcrossRecreation(source: File, target: File): List<Boolean> {
        val restored = CopyOnWriteArrayList<Boolean>()
        val first = CopyOnWriteArrayList<Boolean>()
        var export: ((String, String, (Boolean) -> Unit) -> Unit)? = null
        val tester = StateRestorationTester(rule)
        tester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                export = rememberFutaberFileExporter { restored += it }
            }
        }
        rule.runOnUiThread { export!!(source.path, target.name) { first += it } }
        rule.waitForIdle()
        assertEquals(1, launches.size)
        tester.emulateSavedInstanceStateRestore()
        rule.runOnUiThread { registry.dispatchResult(launches.single(), Uri.fromFile(target)) }
        rule.waitUntil(10_000) { restored.isNotEmpty() }
        assertTrue("the old composition's callback is not called: $first", first.isEmpty())
        return restored
    }

    /** Over a longer file the person picked to replace: the new picture is there whole, with no end of the old one. */
    @Test fun aPendingCopyIsWrittenAfterTheActivityIsMadeAgain() {
        val source = file("futaber-export-source.bin").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val target = file("futaber-export-target.bin").apply { writeBytes(ByteArray(10_000) { 7 }) }
        assertEquals(listOf(true), exportAcrossRecreation(source, target))
        assertTrue(source.readBytes().contentEquals(target.readBytes()))
    }

    /**
     * A copy whose source cannot be read reports failure, and the file the person picked keeps what it had (the export
     * used to empty it first: 8 bytes before, 0 after). Checked by its content, not only the result.
     */
    @Test fun aCopyThatCannotBeWrittenReportsFailureAndKeepsThePersonsFile() {
        val source = file("futaber-export-missing.bin")
        val target = file("futaber-export-failed.bin").apply { writeText("8 bytes!") }
        assertEquals(listOf(false), exportAcrossRecreation(source, target))
        assertEquals("8 bytes!", target.readText())
    }
}
