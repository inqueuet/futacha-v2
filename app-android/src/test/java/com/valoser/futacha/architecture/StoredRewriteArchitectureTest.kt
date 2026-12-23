package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stored list's read says itself whether it read whole (StoredListRead); no other function guesses it afterwards. The
 * drafts' and the pasteboard's separate checks said "whole" for repeats and rows past the count, so the next change
 * wrote the shorter list over the stored one without keeping it aside.
 *
 * Every change of a stored setting says how it read the old value (StoredRewrite, no default). The two forms that keep
 * nothing aside are listed here with where they are used: a new use fails until it is listed and its reason read.
 */
class StoredRewriteArchitectureTest {
    private val separateCheck = Regex("""\bfun\s+\w*(ReadWhole|ReadsWhole|ListUnreadable)\s*\(""")

    /** File → how many changes there declare the old value's rows may be lost, or that it is one value replaced. */
    private val keepsNothingAside = mapOf(
        // fromDisposable: ふたばー風's seen counts and sorts per board (a lost one is shown new again / in the default sort).
        "ui/futaber/FutaberAppLayout.kt" to 2,
        "ui/futaber/FutaberApp.kt" to 1,
        // fromDisposable: ふたったー風's read counts and boundaries (a lost one shows the posts as unread again).
        "ui/ftutter/FtutterThreadHost.kt" to 2,
        // The `.ftt` import: its read counts (disposable), the settings it replaces whole and the board it opens (replacing).
        "ui/ftutter/FtutterAppActions.kt" to 3,
        // replacing: the tab an import opens, one value, written only where none is stored.
        "ui/ftutter/FtutterSharedTabs.kt" to 1,
        // replacing: a statistics count (one number), and the settings one OK chooses (each one value, written together).
        "ui/ftutter/FtutterApp.kt" to 2,
    )

    @Test fun noStoredListIsJudgedWholeApartFromItsRead() {
        val found = ProductionCode.files.filter { separateCheck.containsMatchIn(it.text) }.map { it.path }
        assertEquals(emptyList<String>(), found)
        assertTrue(separateCheck.containsMatchIn("internal fun futaberDraftsReadWhole(stored: String?): Boolean {"))
        assertTrue(separateCheck.containsMatchIn("internal fun futaberStoredListUnreadable(key: String, stored: String?): Boolean = when (key) {"))
    }

    @Test fun everyChangeThatKeepsNothingAsideIsListed() {
        val use = Regex("""StoredRewrite\.(fromDisposable|replacing)\(""")
        val found = ProductionCode.files.associate { file ->
            file.path.replace('\\', '/').substringAfter("shared/src/main/kotlin/") to use.findAll(file.text).count()
        }.filterValues { it > 0 }
        assertEquals(keepsNothingAside, found)
    }
}
