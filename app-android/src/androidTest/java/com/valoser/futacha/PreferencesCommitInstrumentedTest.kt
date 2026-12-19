package com.valoser.futacha

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.commitEdits
import com.valoser.futacha.shared.util.writeHeldValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The tests' SharedPreferences (SplitPreferences) against Android's own: one script on both, each step's answer, what
 * the memory shows and what the disk holds compared. A real commit is made to fail by making its folder read-only
 * (the rename to the backup file and the new file are refused), as a full disk does. What this pins, from Android:
 *
 * - a failed commit answers false and the memory keeps the new values while the disk keeps the earlier ones;
 * - a later commit, even one with no changes, writes the whole memory once the disk is behind (the held values land);
 * - an empty commit with nothing held writes nothing and answers true, whatever the disk would do.
 *
 * Run on the device-protected storage, whose folder the app does not use, so its own settings are never touched.
 */
@RunWith(AndroidJUnit4::class)
class PreferencesCommitInstrumentedTest {
    private val storage = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()

    private data class Seen(val step: String, val written: Boolean, val memory: Map<String, Any?>, val disk: Map<String, Any?>)

    /** The steps; [failing] makes the next commits fail on the disk, [disk] reads what a new process would. */
    private fun script(prefs: SharedPreferences, failing: (Boolean) -> Unit, disk: () -> Map<String, Any?>): List<Seen> {
        val seen = mutableListOf<Seen>()
        fun step(name: String, failNow: Boolean, commit: () -> PreferencesCommit) {
            failing(failNow)
            val answer = commit()
            failing(false)
            seen += Seen(name, answer == PreferencesCommit.Written, prefs.all.toSortedMap(), disk().toSortedMap())
        }
        step("first value written", false) { prefs.commitEdits { putInt("a", 1) } }
        step("a change refused by the disk", true) { prefs.commitEdits { putInt("a", 2) } }
        step("the held values, still refused", true) { prefs.writeHeldValues() }
        step("the held values, written", false) { prefs.writeHeldValues() }
        step("an empty commit with nothing held, disk refusing", true) { prefs.writeHeldValues() }
        step("a remove refused", true) { prefs.commitEdits { remove("a") } }
        step("another key written takes the held remove along", false) { prefs.commitEdits { putInt("b", 1) } }
        step("the same value again, disk refusing", true) { prefs.commitEdits { putInt("b", 1) } }
        return seen
    }

    @Test fun theFakeDoesWhatAndroidDoes() {
        val name = "commit-comparison-${System.nanoTime()}"
        val folder = File(storage.dataDir, "shared_prefs")
        val file = File(folder, "$name.xml")
        val real = try {
            script(
                storage.getSharedPreferences(name, android.content.Context.MODE_PRIVATE),
                failing = { refuse ->
                    folder.mkdirs()
                    check(folder.setWritable(!refuse, true)) { "could not change the folder" }
                },
                disk = { readXml(file) },
            )
        } finally {
            folder.setWritable(true, true)
            storage.deleteSharedPreferences(name)
        }
        assertTrue("the folder really refused: $real", real.any { !it.written })

        var refuse = false
        val fakePrefs = SplitPreferences { if (refuse) SplitPreferences.Outcome.FAIL else SplitPreferences.Outcome.WRITE }
        val fake = script(fakePrefs, failing = { refuse = it }, disk = { fakePrefs.onDisk() })
        real.zip(fake).forEach { (r, f) -> assertEquals("step '${r.step}'", r, f) }
        assertEquals(real.size, fake.size)
    }

    /** The values in a SharedPreferences file as a new process reads them (ints only: the script stores no other kind). */
    private fun readXml(file: File): Map<String, Any?> {
        if (!file.exists()) return emptyMap()
        return Regex("""<int name="([^"]+)" value="(-?\d+)" ?/>""").findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
    }
}
