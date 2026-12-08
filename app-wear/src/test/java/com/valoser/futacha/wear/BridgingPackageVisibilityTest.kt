package com.valoser.futacha.wear

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Gemini 12-07 M-04: BridgingManager binds com.google.android.wearable.app's service; the manifest must make that
// package visible (minSdk 30). The library's own manifest declares no <queries>.
class BridgingPackageVisibilityTest {
    @Test fun theWearOsAppIsVisibleForTheBridgingSetting() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val queries = Regex("""<queries>([\s\S]*?)</queries>""").find(manifest)?.groupValues?.get(1).orEmpty()
        assertTrue(queries.contains("""<package android:name="com.google.android.wearable.app" />"""))
        val app = File("src/main/java/com/valoser/futacha/wear/FutachaWearApplication.kt").readText()
        assertTrue("the setting this is for", app.contains("BridgingManager.fromContext(this).setConfig("))
    }
}
