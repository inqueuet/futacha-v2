package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An あぷ小 upload carries the delete key the form shows (what the person typed or was given), never a key remembered
 * elsewhere. Before, futacha's video and several-picture uploads sent としあき's remembered key ahead of the one in the
 * form, and としあき's own sent its remembered key whatever the form held: the files could not be deleted with the key
 * the person saw, and nothing said so.
 *
 * - Every `uploadCompatUps(` call's delete key argument names no remembered key (`stored…`).
 * - としあき's remembered key is read only by としあき's own files.
 */
class UpsDeleteKeyArchitectureTest {
    private val remembered = Regex("""(?i)stored""")

    /** The text of each `uploadCompatUps(…)` call's arguments, with nested parentheses kept. */
    internal fun callArguments(text: String): List<String> {
        val found = mutableListOf<String>()
        var from = 0
        while (true) {
            val at = text.indexOf("uploadCompatUps(", from).takeIf { it >= 0 } ?: break
            val open = at + "uploadCompatUps".length
            var depth = 0
            var end = open
            while (end < text.length) {
                when (text[end]) { '(' -> depth++; ')' -> { depth--; if (depth == 0) break } }
                end++
            }
            found += text.substring(open + 1, end)
            from = end
        }
        return found
    }

    /** The delete key argument: named `deleteKey =`, else the fourth one. */
    internal fun deleteKeyArgument(arguments: String): String? {
        val parts = mutableListOf<String>()
        var depth = 0
        val part = StringBuilder()
        for (c in arguments) {
            when {
                c == ',' && depth == 0 -> { parts += part.toString().trim(); part.clear() }
                else -> { if (c == '(' || c == '{' || c == '[') depth++; if (c == ')' || c == '}' || c == ']') depth--; part.append(c) }
            }
        }
        if (part.isNotBlank()) parts += part.toString().trim()
        return parts.firstOrNull { it.startsWith("deleteKey") && it.contains('=') }?.substringAfter('=')?.trim()
            ?: parts.getOrNull(3)
    }

    /** The argument names no remembered key, apart from a fallback used only when the form's key is empty. */
    internal fun takesTheFormsKey(argument: String): Boolean =
        !remembered.containsMatchIn(argument.substringBefore(".ifBlank"))

    @Test fun everyUploadCarriesTheFormsKey() {
        val calls = ProductionCode.files
            .filterNot { it.nameWithExtension == "ToshiakiUpsUpload.kt" }
            .flatMap { file -> callArguments(file.text).map { file.nameWithExtension to it } }
        assertTrue("found only ${calls.size} uploads", calls.size >= 8)
        val wrong = calls.mapNotNull { (file, arguments) ->
            val key = deleteKeyArgument(arguments)
            if (key == null || !takesTheFormsKey(key)) "$file: $key" else null
        }
        assertEquals("uploads whose delete key is not the form's", emptyList<String>(), wrong)
    }

    @Test fun onlyToshiakiReadsItsRememberedKey() {
        val outside = ProductionCode.files
            .filter { it.text.contains("toshiakiStoredPostDeleteKey(") }
            .filterNot { it.path.replace('\\', '/').contains("/ui/toshiaki/") }
            .map { it.nameWithExtension }
        assertEquals("files outside としあき reading its remembered delete key", emptyList<String>(), outside)
    }

    /** The rule tells a remembered key from the form's. */
    @Test fun theRuleTellsTheKeys() {
        val stored = callArguments("""uploadCompatUps(c, image, "", storedDeleteKey, appVersion).getOrThrow()""").single()
        assertEquals("storedDeleteKey", deleteKeyArgument(stored))
        assertTrue(!takesTheFormsKey(deleteKeyArgument(stored)!!))
        val named = callArguments("uploadCompatUps(client = c, attachment = a, comment = x, deleteKey = upsDeleteKey, appVersion = v)").single()
        assertTrue(takesTheFormsKey(deleteKeyArgument(named)!!))
        val fallback = callArguments("""uploadCompatUps(c, v, "", deleteKey.ifBlank { storedDeleteKey }, appVersion)""").single()
        assertTrue(takesTheFormsKey(deleteKeyArgument(fallback)!!))
        val nested = callArguments("""uploadCompatUps(c, f(a, b), "", prefs.toshiakiStoredPostDeleteKey(), v)""").single()
        assertTrue(!takesTheFormsKey(deleteKeyArgument(nested)!!))
    }
}
