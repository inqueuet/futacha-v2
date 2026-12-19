package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an app-wide holder shows or keeps (a message, a notice, pictures held for a form) is closed by naming it: the
 * dialog closes the number it shows, a form clears what it owns. A close with nothing to name closed whatever was there
 * by then: the あいもげ messages lost an answer come while an older dialog closed, the settings recovery notice dropped
 * one posted again under its key (and ran its acknowledgement unseen), and a toshiaki form forgot another form's
 * あいもげ pictures.
 *
 * The rule: in an `object` that holds a `MutableStateFlow`, no `clear`, `acknowledge`, `dismiss`, `close`, `consume` or
 * `reset` function takes no parameters, except one only tests call (`@VisibleForTesting`, or a name ending in `ForTest`).
 */
class ClosedByWhatItShowsArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }

    private fun bodyEnd(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return text.length
    }

    private fun found(name: String, text: String): List<String> =
        Regex("""(?m)^\s*(?:(?:internal|private|public)\s+)?object\s+(\w+)[^{\n]*\{""").findAll(text).flatMap { holder ->
            val open = holder.range.last
            val body = text.substring(open, bodyEnd(text, open))
            if ("MutableStateFlow" !in body) return@flatMap emptySequence()
            Regex("""(?m)^((?:\s*@[\w.]+(?:\([^)]*\))?)*)\s*(?:(?:internal|public|private)\s+)?(?:suspend\s+)?fun\s+((?:clear|acknowledge|dismiss|close|consume|reset)\w*)\s*\(\s*\)""")
                .findAll(body)
                .filterNot { fn -> "VisibleForTesting" in fn.groupValues[1] || fn.groupValues[2].endsWith("ForTest") }
                .map { fn -> "$name:${holder.groupValues[1]}.${fn.groupValues[2]}" }
        }.toList()

    @Test
    fun anAppWideHolderIsClosedByNamingWhatItShows() {
        val all = sources.flatMap { (name, text) -> found(name, text) }
        assertEquals("closes with nothing to name", emptyList<String>(), all)
        assertTrue("the holders are seen", sources.count { (_, text) -> Regex("""\bobject\s+\w+""").containsMatchIn(text) && "MutableStateFlow" in text } >= 10)
    }

    @Test
    fun theRuleFindsTheEarlierForms() {
        fun check(text: String) = found("X.kt", blankCommentsAndStrings(text))
        assertEquals(listOf("X.kt:AimogeNotices.clear"), check("""
            object AimogeNotices {
                private val _message = MutableStateFlow<String?>(null)
                fun show(text: String) { _message.value = text }
                fun clear() { _message.value = null }
            }
        """))
        assertEquals(listOf("X.kt:SettingsRecoveryNotices.acknowledge"), check("""
            object SettingsRecoveryNotices {
                private val pendingState = MutableStateFlow<List<Pending>>(emptyList())
                /** Acknowledges the notice on screen. */
                fun acknowledge() { update(pendingState.value.drop(1)) }
            }
        """))
        assertEquals(listOf("X.kt:AimogePendingExtras.clear"), check("""
            object AimogePendingExtras {
                private val held = MutableStateFlow<Held?>(null)
                fun clear() { held.value = null }
                @androidx.annotation.VisibleForTesting
                fun clearAll() { held.value = null }
                internal fun resetForTest() { held.value = null }
                fun clearFor(owner: Any?) { }
            }
        """))
    }
}
