package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ascii2d search's address and switch are written in one change, by one function: a registration saved one by one
 * left the address without the switch (or the other way) after a failure, a kill or a second press, and each screen
 * told 「登録しました」 before either was saved. Every registration dialog of a search goes through the wrapper that saves
 * first and closes after.
 */
class Ascii2dRegistrationArchitectureTest {
    /** A single-key save of either, or either put in a map of values to save. */
    private val writesAKey = Regex("""savePreference\s*\(\s*TOSHIAKI_ASCII2D_(ENABLED|ENDPOINT)_KEY|TOSHIAKI_ASCII2D_(ENABLED|ENDPOINT)_KEY\s+to\b""")
    private val bareDialog = Regex("""\bToshiakiAscii2dRegistrationDialog\s*\(""")

    @Test fun onlyTheSharedFunctionWritesTheTwoSettings() {
        val writers = ProductionCode.files.flatMap { file ->
            file.text.lines().mapIndexedNotNull { i, line -> if (writesAKey.containsMatchIn(line)) "${file.nameWithExtension}:${i + 1}" else null }
        }
        assertEquals(1, writers.size)
        assertTrue(writers.toString(), writers.single().startsWith("ToshiakiGalleryScreen.kt:"))
        val gallery = ProductionCode.files.single { it.nameWithExtension == "ToshiakiGalleryScreen.kt" }.text
        val shared = gallery.substringAfter("internal suspend fun saveToshiakiAscii2dRegistration(").substringBefore("\n\n")
        assertTrue(shared, writesAKey.findAll(shared).count() == 2 && "savePreferences(mapOf(" in shared)
        // The two are one line there: the writer list above counts lines.
    }

    /** The bare dialog: its definition and the wrapper in the gallery file, and the settings screen (which saves first). */
    @Test fun everySearchRegistrationGoesThroughTheWrapper() {
        val uses = ProductionCode.files.associate { it.nameWithExtension to bareDialog.findAll(it.text).count() }.filterValues { it > 0 }
        assertEquals(mapOf("ToshiakiGalleryScreen.kt" to 2, "ToshiakiSettingsScreen.kt" to 1), uses)
        val settings = ProductionCode.files.single { it.nameWithExtension == "ToshiakiSettingsScreen.kt" }.text
        assertTrue(settings.substringAfter("ToshiakiAscii2dRegistrationDialog(").substringBefore("editing = true").contains("saveToshiakiAscii2dRegistration(store, endpoint)"))
    }

    @Test fun theRuleFindsAWriteOfOneKey() {
        assertTrue(writesAKey.containsMatchIn("store.savePreference(TOSHIAKI_ASCII2D_ENABLED_KEY, \"ON\")"))
        assertTrue(writesAKey.containsMatchIn("mapOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY to endpoint)"))
        assertTrue(!writesAKey.containsMatchIn("preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]"))
        assertTrue(!writesAKey.containsMatchIn("setOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY, TOSHIAKI_ASCII2D_ENABLED_KEY)"))
    }
}
