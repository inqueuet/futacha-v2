package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a device test takes from the system, it takes the real way: a volume key goes through the activity (a key given to
 * the mode's own holder passed with the activity dropping every key), the activities started are recorded by their
 * intents (a count by an `IntentFilter` without a scheme never counts an address), and "the keyboard is up" is asked of
 * the system by one helper (a focused field has no keyboard when the device has a hardware one).
 */
class DeviceTestHelpersArchitectureTest {
    private class Rule(val what: String, val found: Regex, val allowed: Map<String, String>)

    private val rules = listOf(
        Rule(
            "a volume key given to the holder instead of the activity (inject the key)",
            Regex("""\bmodeVolumeKeys\b|\bLocalModeVolumeKeys\b[^\n]*\.current\.dispatch"""), emptyMap()
        ),
        Rule(
            "started activities counted without their intents (recordingStartedIntents)",
            Regex("""\bActivityMonitor\s*\(|\baddMonitor\s*\("""), mapOf("StartedIntents.kt" to "the helper itself")
        ),
        Rule(
            "the keyboard asked of the system outside ShownKeyboard.kt",
            Regex("""\bType\.ime\(\)|\bisAcceptingText\b|mInputShown"""), mapOf(
                "ShownKeyboard.kt" to "the helper itself",
                "FutaberSystemNavigationInstrumentedTest.kt" to "the size of the insets, not whether the keyboard is up",
                "FutaberSheetsInstrumentedTest.kt" to "the inset of a dialog's own window",
                "FtutterPostGuidanceInstrumentedTest.kt" to "the inset written into a failure's message",
            )
        ),
    )

    private fun broken(rule: Rule, files: Map<String, String>): Set<String> = files
        // A string is where a shell command stands, so only the comments are taken out.
        .filterValues { text -> rule.found.containsMatchIn(text.lineSequence().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }.joinToString("\n")) }
        .keys.map { it.substringAfterLast('/') }.toSet()

    @Test fun deviceTestsTakeKeysIntentsAndTheKeyboardFromTheSystem() {
        assertTrue("no device tests read", TestCode.onDevice.size > 100)
        rules.forEach { rule ->
            assertEquals(rule.what, rule.allowed.keys.toSortedSet(), broken(rule, TestCode.onDevice).toSortedSet())
        }
    }

    /** A test that names the keyboard's place asks that it is up, or its line is compared with nothing. */
    @Test fun theTestsAboutTheKeyboardWaitForIt() {
        val about = Regex("""(?i)above(?:The)?(?:Bar|Ime|Keyboard)|CaretAbove|FormIme""")
        val named = TestCode.onDevice.filterKeys { about.containsMatchIn(it.substringAfterLast('/')) }
        assertTrue("no tests about the keyboard read", named.size >= 2)
        assertEquals(emptyList<String>(), named.filterValues { !Regex("""\bawait(?:Risen)?Keyboard\w*\s*[({]""").containsMatchIn(TestCode.code(it)) }.keys.toList())
    }

    /** The names of the [PlannedFailures] of a file that no test of it asks about at the end. */
    private fun notAskedAbout(text: String): List<String> = TestCode.code(text).let { code ->
        Regex("""\b(\w+)\s*=\s*PlannedFailures\s*\(""").findAll(code).map { it.groupValues[1] }
            .filterNot { Regex("""\b$it\.assertHappened\s*\(""").containsMatchIn(code) }.toList()
    }

    /** A test about a failure fails when the failure it put in never came: it tried nothing. */
    @Test fun everyPlannedFailureIsAskedAbout() {
        val using = TestCode.files.filterValues { "= PlannedFailures(" in it }
        assertTrue("no planned failures read", using.isNotEmpty())
        assertEquals(emptyMap<String, List<String>>(), using.mapValues { notAskedAbout(it.value) }.filterValues { it.isNotEmpty() })
        assertEquals(listOf("full"), notAskedAbout("val full = PlannedFailures(\"x\")\nfun a() { full.fail(e) }"))
    }

    @Test fun theRulesFindTheEarlierTests() {
        val earlier = mapOf(
            "a/Keys.kt" to "fun a() { rule.activity.modeVolumeKeys.dispatch(KeyEvent(ACTION_DOWN, KEYCODE_VOLUME_UP)) }",
            "a/Links.kt" to "val m = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW), null, true)",
            "a/Ime.kt" to "val up = shell(\"dumpsys input_method\").contains(\"mInputShown=true\")",
            "a/Fine.kt" to "// modeVolumeKeys\nfun a() = recordingStartedIntents { }",
        )
        assertEquals(listOf(setOf("Keys.kt"), setOf("Links.kt"), setOf("Ime.kt")), rules.map { broken(it, earlier) })
    }
}
