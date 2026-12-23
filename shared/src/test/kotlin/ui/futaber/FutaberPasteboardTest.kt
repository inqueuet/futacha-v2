package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.classicBackupExportPreferences
import com.valoser.futacha.shared.classic.classicBackupRestorePreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys

/** The writing screen's "ペーストボード" keeps texts and pictures of this device (FutaberPasteboard.kt). */
class FutaberPasteboardTest {
    @Test fun keptTextsAreNewestFirstAndATextKeptAgainMovesUpInsteadOfDoubling() {
        val one = futaberPasteboardWithText(emptyList(), "定型１", "a")
        val two = futaberPasteboardWithText(one, "定型２", "b")
        assertEquals(listOf("定型２", "定型１"), two.map { it.text })
        val again = futaberPasteboardWithText(two, "定型１", "c")
        assertEquals(listOf("a", "b"), again.map { it.id })
        assertEquals(two, futaberPasteboardWithText(two, "  \n", "d"))
    }

    /** Longer than a row holds: refused with a message, never cut; up to it, kept whole. */
    @Test fun aTextIsKeptWholeOrRefused() {
        for (length in listOf(1, FUTABER_PASTEBOARD_MAX_TEXT_CHARS - 1, FUTABER_PASTEBOARD_MAX_TEXT_CHARS)) {
            val text = "あ".repeat(length)
            assertEquals(text, futaberPasteboardWithText(emptyList(), text, "e").single().text)
        }
        for (length in listOf(FUTABER_PASTEBOARD_MAX_TEXT_CHARS + 1, 5_000)) {
            val refused = kotlin.test.assertFailsWith<FutaberListFullException> { futaberPasteboardWithText(emptyList(), "あ".repeat(length), "e") }
            assertEquals(FUTABER_PASTE_TEXT_TOO_LONG_NOTICE, refused.notice)
        }
    }

    @Test fun theListSurvivesItsStoredFormAndDropsRowsItCannotUse() {
        val items = futaberPasteboardWithImage(
            futaberPasteboardWithText(emptyList(), "テンプレ", "t1"),
            futaberPasteboardImageLocator("i1", "res.png"), "res.png", "i1"
        )
        val encoded = encodeFutaberPasteboard(items)
        assertEquals(items, decodeFutaberPasteboard(encoded))
        // A picture outside this mode's folder (an edited value, another mode's draft file) is never read through the list.
        val foreign = """[{"id":"x","imageLocator":"private/compat_post_attachments/abc-def/a.png"},{"id":"y","text":"ok"}]"""
        assertEquals(listOf("y"), decodeFutaberPasteboard(foreign).map { it.id })
        assertTrue(decodeFutaberPasteboard("not json").isEmpty())
        assertTrue(decodeFutaberPasteboard(null).isEmpty())
    }

    /** Past the count, and past the stored size: refused, and what is stored stays; up to them every row is kept. */
    @Test fun aRowThatDoesNotFitIsRefusedAndNoOlderRowGoes() {
        for (textChars in listOf(1, 900)) {
            var items = emptyList<FutaberPasteItem>()
            var refused = false
            for (index in 0..FUTABER_PASTEBOARD_MAX_ITEMS) {
                val next = futaberPasteboardWithText(items, "定型文$index" + "あ".repeat(textChars), "id$index")
                val encoded = try { encodeFutaberPasteboard(next) } catch (_: FutaberPasteboardFullException) { refused = true; break }
                assertTrue(encoded.length <= 18_000)
                assertEquals(next, decodeFutaberPasteboard(encoded))
                items = next
            }
            assertTrue(refused, "$textChars characters each: never full")
            if (textChars == 1) assertEquals(FUTABER_PASTEBOARD_MAX_ITEMS, items.size)
        }
    }

    @Test fun picturesLiveInTheModesOwnFolderOnly() {
        val locator = futaberPasteboardImageLocator("lq3-1a", "レス画像.JPG")
        assertEquals("$FUTABER_PASTEBOARD_DIRECTORY/lq3-1a.jpg", locator)
        assertTrue(futaberOwnsPasteboardFile(locator))
        assertFalse(futaberOwnsPasteboardFile("$FUTABER_PASTEBOARD_DIRECTORY/../secret"))
        assertFalse(futaberOwnsPasteboardFile("$FUTABER_PASTEBOARD_DIRECTORY/a/b.png"))
        assertFalse(futaberOwnsPasteboardFile("private/compat_post_attachments/x/y.png"))
        assertEquals("$FUTABER_PASTEBOARD_DIRECTORY/item", futaberPasteboardImageLocator("../", "noext"))
    }

    @Test fun aKeptTextGoesOnItsOwnLineAfterWhatIsWritten() {
        assertEquals("定型", futaberInsertPaste("", "定型"))
        assertEquals("本文\n定型", futaberInsertPaste("本文", "定型"))
        assertEquals("本文\n定型", futaberInsertPaste("本文\n", "定型"))
    }

    @Test fun theListIsNeitherWrittenToNorRestoredFromABackup() {
        val preferences = mapOf(FutaberPreferenceKeys.PASTEBOARD to "[]", FutaberPreferenceKeys.THEME to "dark")
        assertEquals(setOf(FutaberPreferenceKeys.THEME), classicBackupExportPreferences(preferences).keys)
        assertEquals(setOf(FutaberPreferenceKeys.THEME), classicBackupRestorePreferences(preferences).keys)
    }
}
