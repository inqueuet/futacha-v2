package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * としあき(仮)'s settings screens save a preference only through `saveShownSetting`, which makes each save say how the screen
 * shows the setting (`ToshiakiShownSetting`: the store's value, a copy changed after the save, or a copy put back from
 * the store when the save fails and no later change was asked). A save in a plain `launchSettingsSafely` block only said
 * its failure, and the screen kept showing the value that was not saved.
 */
class SettingsShownSaveArchitectureTest {
    @Test fun noSettingsScreenSavesAPreferenceOutsideTheShownSave() {
        val files = ProductionCode.files.filter { it.nameWithExtension.startsWith("ToshiakiSettings") && it.nameWithExtension.endsWith(".kt") }
        assertTrue("the settings screens are seen", files.any { it.nameWithExtension == "ToshiakiSettingsScaffold.kt" })
        val breaking = files.flatMap { file -> plainSaves(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" } }
        assertEquals("preference saves in a plain launch", emptyList<String>(), breaking)
    }

    @Test fun theCheckFindsTheEarlierForm() {
        val earlier = """
            cacheEnabled = false
            launchSettingsSafely { store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "OFF") }
            launchSettingsSafely(ToshiakiSettingsWork.cacheLocationChange.takeIf { cacheLocationEntry }) {
                runSuspendCatchingPreservingCancellation { applyCompatCacheLocationChange(savePreference = { value -> store.savePreference(key, value) }) }
            }
            launchSettingsSafely { val removed = toshiakiReacquireFutabaCookies(repository) }
            saveShownSetting(setOf(key), ToshiakiShownSetting.FromStore) { store.savePreference(key, "ON") }
        """
        assertEquals(2, plainSaves(earlier).size)
    }

    /** Each `launchSettingsSafely` call whose block saves a preference (by its first line). */
    private fun plainSaves(code: String): List<String> = CALL.findAll(code).mapNotNull { match ->
        var at = match.range.last
        if (code[at] == '(') {
            at++
            var depth = 1
            while (at < code.length && depth > 0) { when (code[at]) { '(' -> depth++; ')' -> depth-- }; at++ }
        }
        while (at < code.length && code[at].isWhitespace()) at++
        if (at >= code.length || code[at] != '{') return@mapNotNull null
        val start = at
        var depth = 0
        do { when (code[at]) { '{' -> depth++; '}' -> depth-- }; at++ } while (at < code.length && depth > 0)
        code.substring(start, at).takeIf { SAVE.containsMatchIn(it) }?.let { code.substring(match.range.first, start).trim() }
    }.toList()

    private val CALL = Regex("""\blaunchSettingsSafely\s*[({]""")
    private val SAVE = Regex("""\.savePreferences?\s*\(""")
}
