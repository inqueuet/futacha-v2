package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a post of ふたばー風 is sent with (its name, mail, confirmation and delete key) is read in one place, through
 * FutaberAskedSettings: a value read from the store alone is the one from before while a change is being saved, and a post
 * sent then went out with it.
 */
class AskedPostSettingsArchitectureTest {
    private val storedKey = Regex("""\bobservedLastUsedDeleteKey\b""")
    private val storedRows = Regex("""\bFutaberPostSettings\.from\((?!askedPostRows\))""")
    private val keyWrite = Regex("""\bsetLastUsedDeleteKey\(""")

    private fun uses(use: Regex): Map<String, Int> = ProductionCode.files.map { it.path.replace('\\', '/') to it.text }
        .filter { (path, _) -> "/ui/futaber/" in path }
        .associate { (path, text) -> path.substringAfterLast('/') to use.findAll(text).count() }.filterValues { it > 0 }

    @Test fun thePostSettingsAreReadThroughTheAskedOnes() {
        assertEquals(mapOf("FutaberApp.kt" to 1), uses(storedKey))
        assertEquals(emptyMap<String, Int>(), uses(storedRows))
        // The settings page's change, and the key remembered once a post is out.
        assertEquals(mapOf("FutaberApp.kt" to 1, "FutaberAppActions.kt" to 1), uses(keyWrite))
    }
}
