package com.valoser.futacha.shared.ui.toshiaki

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Every setting on としあき(仮)'s and ふたちゃ's pages is in the help, under the name the screen shows, and says what it does. */
class SettingsHelpTest {
    private fun pages() = toshiakiRootSettingsGroups("", includeAppStateEntries = true).flatMap { it.second }.map { "root" to it } +
        SETTINGS_HELP_PATHS.filter { it != "image_search" }.flatMap { path ->
            toshiakiSettingsGroups(path, modernPresentation = false, includeAppStateEntries = true).flatMap { it.second }.map { path to it }
        } + futachaOnlySettings()

    private fun rows() = pages().filter { (_, entry) -> entry.enabled && entry.title.isNotEmpty() }

    @Test fun everySettingSaysWhatItDoes() {
        assertTrue(rows().size > 100, "only ${rows().size} settings were looked at")
        assertEquals(emptyList(), rows().filter { (path, entry) -> entry.route !in SETTINGS_HELP_PATHS && settingsHelpText(entry) == null }
            .map { (path, entry) -> "$path: ${entry.title} (${entry.preferenceKey})" })
        val html = settingsHelpHtmlSection()
        assertEquals(emptyList(), rows().filter { it.second.title !in html }.map { it.second.title })
    }

    @Test fun whatASettingStartsAsIsOneOfItsChoices() {
        val chosen = rows().filter { (path, entry) -> path != "root" && toshiakiPreferenceOptions(path, entry).isNotEmpty() && !toshiakiIsBooleanPreference(path, entry) }
        assertTrue(chosen.size > 40, "only ${chosen.size} settings with choices were looked at")
        assertEquals(emptyList(), chosen.filter { (path, entry) -> settingsHelpStart(path, entry) !in toshiakiPreferenceOptions(path, entry) }
            .map { (path, entry) -> "$path: ${entry.title}: ${settingsHelpStart(path, entry)} of ${toshiakiPreferenceOptions(path, entry)}" })
    }

    @Test fun nothingIsSaidOfASettingThatIsNotThere() {
        // The あいもげ rows are listed only while あいもげ is on, which a unit test is not.
        val there = rows().flatMap { listOfNotNull(it.second.preferenceKey, it.second.route) }.toSet() + setOf("aimoge", TOSHIAKI_AIMOGE_CALENDAR_KEY, TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY)
        assertEquals(emptySet(), settingsHelpTexts.keys - there)
    }

    /** The rows ToshiakiSettingsScaffold draws itself, outside the lists: every name its controls are read by. */
    @Test fun everyRowAPageDrawsItselfIsDescribed() {
        val source = listOf("src/main/kotlin/ui/toshiaki/ToshiakiSettingsScaffold.kt", "shared/src/main/kotlin/ui/toshiaki/ToshiakiSettingsScaffold.kt")
            .map(::File).first { it.isFile }.readText()
        val drawn = Regex("""toshiakiControlLabel\("([^"]+)"\)""").findAll(source).map { it.groupValues[1] }.toSet() +
            Regex("""val label = if \(viewer\) "([^"]+)" else "([^"]+)"""").findAll(source).flatMap { it.groupValues.drop(1) }
        assertTrue(drawn.size >= 6, "found only $drawn")
        val described = settingsHelpOwnRows.values.flatten().map { it.first.substringBefore("（最初は") }.toSet()
        assertEquals(emptySet(), drawn - described)
    }

    @Test fun theSectionIsOneThatTheSearchAndTheSingleSectionReadersCanCut() {
        val html = settingsHelpHtmlSection()
        assertEquals(1, Regex("<div\\b").findAll(html).count())
        assertEquals(1, Regex("</div>").findAll(html).count())
        val whole = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        assertEquals(1, Regex("id=\"setting\"").findAll(whole).count())
        assertTrue(searchHelp(helpSearchSections(whole), "ボリュームキー").size >= 2)
        assertFalse("ファイル操作を無効にする" in whole)
    }
}
