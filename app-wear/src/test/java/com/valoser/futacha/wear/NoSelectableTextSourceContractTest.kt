package com.valoser.futacha.wear

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The watch is built without ComposeSelectionGuardFactory and its SafeTextClassification copy
 * (Phase 9, 9-2) because no watch screen lets text be selected or typed. If one ever does, that
 * reason is gone: put the guard back (see app-android/build.gradle.kts) before adding it.
 */
class NoSelectableTextSourceContractTest {
    private val forbidden = Regex("""\b(SelectionContainer|BasicTextField|TextField|OutlinedTextField|BasicSecureTextField)\b""")

    @Test
    fun noWatchSourceSelectsOrEditsText() {
        val roots = listOf(File("src/main"), File("../core-wearable/src"))
        roots.forEach { assertTrue("missing ${it.absolutePath}", it.isDirectory) }
        val offenders = roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .filter { forbidden.containsMatchIn(it.readText()) }
                .map { it.path }
                .toList()
        }
        assertTrue("selectable or editable text on the watch: $offenders", offenders.isEmpty())
    }
}
