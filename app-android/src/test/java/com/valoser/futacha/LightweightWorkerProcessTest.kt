package com.valoser.futacha

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-3: the debug-only `:migration_kill_test` process (12-S0) ran the whole FutachaApplication start, opening the
 * user's database, because it was missing from the light processes. Every separate process the debug manifest
 * declares is a fault injector that must skip that start.
 */
class LightweightWorkerProcessTest {
    private val pkg = "com.valoser.futacha"

    @Test fun theMigrationKillTestProcessSkipsTheAppStart() {
        assertTrue(isLightweightWorkerProcessName(pkg, "$pkg:migration_kill_test"))
        assertTrue(isLightweightWorkerProcessName(pkg, "$pkg:ai"))
        assertFalse(isLightweightWorkerProcessName(pkg, pkg))
        assertFalse(isLightweightWorkerProcessName(pkg, null))
    }

    @Test fun everyDebugManifestProcessIsALightProcess() {
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/debug/AndroidManifest.xml"))
        val android = "http://schemas.android.com/apk/res/android"
        val all = manifest.getElementsByTagName("*")
        val processes = (0 until all.length).mapNotNull { index ->
            all.item(index).attributes?.getNamedItemNS(android, "process")?.nodeValue
        }
        assertEquals(3, processes.size)
        processes.forEach { process ->
            assertTrue(process, isLightweightWorkerProcessName(pkg, pkg + process))
        }
    }
}
