package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A setting a pick writes when it ends is changed by hand under the same numbered requests (`LatestChanges`): the
 * menu's background chosen while a picture was being read went back to the picture once the read ended, since the choice
 * took no number and the pick was still the newest.
 */
class SettingBesideAPickArchitectureTest {
    /** The setting a pick also writes, with the file it is chosen in. */
    private val settings = mapOf("FUTABER_MENU_BACKGROUND_KEY" to "FutaberWallpaper.kt")

    @Test fun aChoiceBesideAPickTakesItsTurn() {
        settings.forEach { (key, file) ->
            val code = blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == file }.text)
            assertTrue("$key is no longer changed in $file", Regex("""onSettingChange\(\s*$key""").containsMatchIn(code))
            assertEquals("choices of $key that take no number", 0, choicesWithoutATurn(code, key))
        }
        assertEquals(1, choicesWithoutATurn("Choice(kind) { onSettingChange(KEY, kind.persisted) }", "KEY"))
        assertEquals(0, choicesWithoutATurn("Choice(kind) { if (kind != Image) { val _ = changes.ask(slot) }\n onSettingChange(KEY, kind.persisted) }", "KEY"))
    }

    private fun choicesWithoutATurn(code: String, key: String) = Regex("""onSettingChange\(\s*$key""").findAll(code).count { call ->
        "changes.ask(" !in code.substring((call.range.first - 160).coerceAtLeast(0), call.range.first)
    }
}
