package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The launcher's shortcuts are changed in one place, and what the launcher shows is read back with the pinned ones
 * (CLAUDE.md, failure 13 and cross-component 3). The continue-reading shortcut looked only at the dynamic shortcut, so a
 * pinned one kept the title and thread of what was read after the history was deleted and the lock set; and a hide the
 * launcher refused was never tried again, because a flag said it was done. Now [ShortcutManagerCompat] is called only by
 * the launcher adapter, whose every change [com.valoser.futacha.ContinueShortcutOwner] reads back and tries again.
 */
class LauncherShortcutArchitectureTest {
    private val launcherApi = Regex("""\bShortcutManager(Compat)?\b""")
    private val owner = "ReadAloudContinueShortcuts.kt"
    private val adapter = "AndroidContinueShortcutLauncher"

    private val code by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    @Test fun theLauncherIsAskedInOnePlaceOnly() {
        val users = code.filter { (_, text) -> launcherApi.containsMatchIn(text) }.map { it.first }.distinct()
        assertEquals("files that use the launcher's shortcuts", listOf(owner), users)
    }

    @Test fun whatTheLauncherShowsIsReadWithThePinnedOnes() {
        val dynamicOnly = code.filter { (_, text) -> "getDynamicShortcuts(" in text }.map { it.first }
        assertEquals("reads of the dynamic shortcuts alone (a pinned one is missed)", emptyList<String>(), dynamicOnly)
        assertEquals(listOf<String>(), problemsOf(code.single { it.first == owner }.second))
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        val before = "object S {\n fun hide() { ShortcutManagerCompat.pushDynamicShortcut(c, s) }\n" +
            " private class $adapter : L {\n override fun push() = ShortcutManagerCompat.pushDynamicShortcut(c, s)\n }\n}\n"
        assertEquals(listOf("pushDynamicShortcut outside $adapter"), problemsOf(before))
        val readingDynamic = "object S {\n private class $adapter : L {\n override fun shown() = ShortcutManagerCompat.getShortcuts(c, FLAG_MATCH_DYNAMIC)\n }\n}\n"
        assertEquals(listOf("a read without FLAG_MATCH_PINNED"), problemsOf(readingDynamic))
        val after = "object S {\n private class $adapter : L {\n override fun shown() = ShortcutManagerCompat.getShortcuts(c, FLAG_MATCH_DYNAMIC or FLAG_MATCH_PINNED)\n" +
            " override fun push() = ShortcutManagerCompat.pushDynamicShortcut(c, s)\n }\n}\n"
        assertEquals(emptyList<String>(), problemsOf(after))
    }

    /** Each change of the launcher outside the adapter's class body, and each read that leaves the pinned ones out. */
    private fun problemsOf(text: String): List<String> {
        val start = Regex("""class\s+$adapter\b""").find(text)?.range?.first ?: return listOf("no $adapter")
        val open = text.indexOf('{', start)
        var depth = 0
        var end = open
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) { end = i; break }
            }
        }
        val writes = Regex("""ShortcutManagerCompat\.(pushDynamicShortcut|updateShortcuts|removeDynamicShortcuts|setDynamicShortcuts|addDynamicShortcuts|disableShortcuts|enableShortcuts|removeAllDynamicShortcuts|removeLongLivedShortcuts|requestPinShortcut)\(""")
        val outside = writes.findAll(text).filter { it.range.first !in open..end }.map { "${it.groupValues[1]} outside $adapter" }.toList()
        val reads = Regex("""ShortcutManagerCompat\.getShortcuts\(([^)]*)\)""").findAll(text)
            .filter { "FLAG_MATCH_PINNED" !in it.groupValues[1] }.map { "a read without FLAG_MATCH_PINNED" }.toList()
        return outside + reads
    }
}
