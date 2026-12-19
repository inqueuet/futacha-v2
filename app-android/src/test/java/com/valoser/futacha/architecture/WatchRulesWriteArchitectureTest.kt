package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A change or an export of the watch rules starts from the rules as stored, never from the rules to show. The rules
 * to show read an unreadable stored value as none, and the export wrote that as an empty list (which the restore
 * then took as "no rules"); an edit built on it would have replaced the stored rules with only the new one.
 *
 * The rule, over the production code:
 * - no `saveRules(` call: a person's change goes through `editRules` (reads the stored rules, refuses unreadable ones,
 *   writes only while they are unchanged); `saveRules` is for tests;
 * - no `watchRulesToShow(` inside an `editRules` call or a `ClassicWatchNgBackup(` (the exported file).
 */
class WatchRulesWriteArchitectureTest {
    private fun closeOf(text: String, open: Int): Int {
        val pair = mapOf('(' to ')', '{' to '}')
        val stack = ArrayDeque<Char>()
        for (i in open until text.length) {
            val c = text[i]
            if (c in pair.keys) stack.addLast(pair.getValue(c))
            else if (stack.isNotEmpty() && c == stack.last()) { stack.removeLast(); if (stack.isEmpty()) return i }
        }
        return text.length
    }

    private fun found(name: String, text: String): List<String> = buildList {
        Regex("""\.saveRules\s*\(""").findAll(text).forEach { add("$name: saveRules") }
        Regex("""(?:\beditRules|\bClassicWatchNgBackup)\s*(?=[({])""").findAll(text).forEach { call ->
            val open = call.range.last + 1
            // editRules(change) or editRules { }; a trailing lambda after (...) belongs to the call too.
            var end = closeOf(text, open)
            val after = text.substring(end + 1).trimStart()
            if (text[open] == '(' && after.startsWith("{")) end = closeOf(text, text.indexOf('{', end + 1))
            if ("watchRulesToShow(" in text.substring(open, end)) add("$name: ${call.value.trim()} built from the rules to show")
        }
    }

    @Test
    fun aChangeOrAnExportOfTheWatchRulesStartsFromTheStoredRules() {
        val found = ProductionCode.files.flatMap { found(it.nameWithExtension, blankCommentsAndStrings(it.text)) }
            .filterNot { it == "ClassicWatcherRepository.kt: saveRules" }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun theRuleFindsTheEarlierForms() {
        assertEquals(listOf("X.kt: saveRules"), found("X.kt", """
            editLock.withLock { repository.saveRules(change(watchRulesToShow(store.preferences.first()))) }
        """))
        assertEquals(listOf("X.kt: ClassicWatchNgBackup built from the rules to show"), found("X.kt", """
            ClassicWatchNgBackup(
                watchWords = words,
                watchRules = if (KEY in backup.preferences) watchRulesToShow(backup.preferences) else null
            )
        """))
        assertEquals(listOf("X.kt: editRules built from the rules to show"), found("X.kt", """
            repository.editRules { _ -> watchRulesToShow(preferences) + rule }
        """))
        assertEquals(emptyList<String>(), found("X.kt", """
            repository.editRules { stored -> stored + rule }
            val shown = watchRulesToShow(preferences)
        """))
    }
}
