package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a backup or a move to a new device takes from the phone and the watch, in both forms of rules: the old
 * `full-backup-content` (API 26-30; with `allowBackup="false"` no backup runs there at all) and the new
 * `data-extraction-rules` (API 31 and up, where a move to a new device still runs with `allowBackup="false"` and only
 * these rules hold it back). Both apps name `root` in both forms.
 *
 * What that does was tried on an API 35 emulator: naming `root` alone keeps neither `files/`, `databases/`,
 * `shared_prefs/` nor the device-protected folders out of a move to a new device; each has a domain of its own. Whether
 * they should stay out, and the app-scoped external folders (`external`: saved threads, the debug log) go on moving, is
 * the owner's to decide: this test holds the rules as they are until then.
 */
class BackupRulesArchitectureTest {
    private fun file(path: String) = listOf(path, "../$path").map(::File).first { it.isFile }

    private val apps = listOf("app-android", "app-wear")

    @Test fun bothAppsTurnBackupOffAndPointAtBothFormsOfRules() {
        apps.forEach { app ->
            val manifest = file("$app/src/main/AndroidManifest.xml").readText()
            assertTrue("$app: allowBackup off", Regex("""android:allowBackup="false"""").containsMatchIn(manifest))
            assertTrue("$app: new rules", "android:dataExtractionRules=\"@xml/data_extraction_rules\"" in manifest)
            assertTrue("$app: old rules", "android:fullBackupContent=\"@xml/backup_rules\"" in manifest)
        }
    }

    @Test fun bothFormsNameTheSameDomainOnBothApps() {
        apps.forEach { app ->
            val extraction = file("$app/src/main/res/xml/data_extraction_rules.xml").readText()
            listOf("cloud-backup", "device-transfer").forEach { section ->
                val body = Regex("""<$section>([\s\S]*?)</$section>""").find(extraction)?.groupValues?.get(1)
                assertTrue("$app: $section is there", body != null)
                assertEquals("$app: $section keeps root out", listOf("root" to "."), excludes(checkNotNull(body)))
                assertTrue("$app: $section includes nothing", "<include" !in body)
            }
            val full = file("$app/src/main/res/xml/backup_rules.xml").readText()
            assertEquals("$app: old rules keep root out", listOf("root" to "."), excludes(full))
            assertTrue("$app: old rules include nothing", "<include" !in full)
        }
    }

    private fun excludes(xml: String): List<Pair<String, String>> =
        Regex("""<exclude\s+domain="([^"]+)"\s+path="([^"]+)"\s*/>""").findAll(xml).map { it.groupValues[1] to it.groupValues[2] }.toList()
}
