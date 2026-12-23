package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A SharedPreferences write is committed (`commit()`, its answer read) unless [MAY_BE_LOST] says why losing it to a
 * process ended before the disk took it does no harm. `apply()` (and core-ktx `edit { }`, which applies) writes later
 * and tells nothing: the watch-word alerts' record of what was notified was applied from a worker, and a process ended
 * meanwhile posted the same alerts again.
 */
class PreferenceWriteArchitectureTest {
    @Test fun aPreferenceWriteThatMustLastIsCommitted() {
        val found = ProductionCode.files.flatMap { file -> appliedWrites(file.text).map { "${file.nameWithExtension}#$it" } }.toSet()
        assertEquals("preference writes applied later where their loss matters", emptySet<String>(), found - MAY_BE_LOST.keys)
        assertEquals("places listed that no longer apply a write", emptySet<String>(), MAY_BE_LOST.keys - found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            class SharedPreferencesWatchAlertLedgerStore(context: Context) : WatchAlertLedgerStore {
                override fun write(serialized: String) {
                    prefs.edit {
                        putString(ENTRIES_KEY, serialized)
                    }
                }
                fun older(value: String) {
                    prefs.edit().putString(KEY, value).apply()
                }
                fun fine(value: String): Boolean = prefs.edit().putString(KEY, value).commit()
                fun text(state: TextFieldState) { state.edit { replace(0, length, "x") } }
                suspend fun store() { context.dataStore.edit { it[key] = 1 } }
            }
        """.trimIndent()
        assertEquals(listOf("write", "older"), appliedWrites(earlier))
    }

    private companion object {
        /** Preference writes applied later, and why their loss does no harm. */
        val MAY_BE_LOST = mapOf(
            "ImagePickerButton.kt#rememberedCompatPickerComponent" to "forgets the picker last used: the chooser shows again",
            "ImagePickerButton.kt#rememberCompatPickerComponent" to "the picker last used: lost, the chooser shows again",
            "VersionChecker.kt#onUpdateShown" to "the version offered: lost, the same offer shows once more",
            "MainActivity.kt#recoverSupportPurchasesIfDue" to "the time of the last purchase recovery: lost, it runs again sooner",
            "UnshownModeNotice.kt#of" to "written on the main thread: lost, the notice shows again",
            "FutachaApplication.kt#onCreate" to "the time the last immediate refresh was asked: lost, one is asked again",
            "OutdatedWatchNotice.kt#dismiss" to "the notice dismissed: lost, it shows again",
            "LegacyDataItemCleanup.kt#runOnce" to "the cleanup's done mark: lost, the cleanup (which can run twice) runs again",
            "WatchPhoneStatusStore.kt#recordSample" to "a clock sample: lost, the next exchange measures again",
        )

        private val FUNCTION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")
        private val APPLIED = listOf(
            // core-ktx's edit { } applies unless told commit = true (whose answer it drops); not a text field's or DataStore's.
            Regex("""(?<!dataStore|[sS]tate)\.edit\s*\{"""),
            Regex("""\.edit\(\)(?:(?!\.commit\(\))[\s\S]){0,400}?\.apply\(\)"""),
        )

        fun appliedWrites(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            val starts = FUNCTION.findAll(code).toList()
            return APPLIED.flatMap { pattern -> pattern.findAll(code).map { it.range.first } }.sorted().mapNotNull { at ->
                starts.lastOrNull { it.range.first < at }?.groupValues?.get(1)
            }.distinct()
        }
    }
}
