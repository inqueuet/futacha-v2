package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An exported launcher alias lets any app send an explicit intent past the alias's MAIN/LAUNCHER filter, straight to the
 * activity it targets. Before, MainActivity read a share or a link sent through `.MainActivityAliasCurrent` as if it came
 * through ExternalIntentActivity: in the sender's task, past the stop rule. Every activity an alias leads to passes the
 * intent through `aliasEntryOf` before it reads it, in `onCreate` and in `onNewIntent`.
 */
class LauncherAliasDoorArchitectureTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    /** What in [source] reads the intent before `aliasEntryOf` has decided it, in onCreate or onNewIntent. */
    private fun readsBeforeTheDoor(text: String): List<String> {
        val source = blankCommentsAndStrings(text)
        val problems = mutableListOf<String>()
        val onCreate = source.substringAfter("override fun onCreate(", "").substringBefore("\n    }")
        val afterSuper = onCreate.substringAfter("super.onCreate(", "")
        val beforeDoor = afterSuper.substringBefore("aliasEntryOf(", missingDelimiterValue = "\u0000")
        when {
            onCreate.isEmpty() -> problems += "no onCreate"
            beforeDoor == "\u0000" -> problems += "onCreate never asks aliasEntryOf"
            Regex("""\bintent\b""").containsMatchIn(beforeDoor.substringAfter(")")) -> problems += "onCreate reads the intent first"
            !Regex("""setIntent\(\s*\w+\.asPlainLaunch\(\)\s*\)""").containsMatchIn(afterSuper) -> problems += "onCreate keeps what an alias carried"
        }
        val newIntent = Regex("""override fun onNewIntent\((\w+): Intent\)([\s\S]*?)\n    }""").find(source)
        if (newIntent != null) {
            val param = newIntent.groupValues[1]
            val body = newIntent.groupValues[2]
            val before = body.substringBefore("aliasEntryOf(", missingDelimiterValue = "\u0000")
            if (before == "\u0000") problems += "onNewIntent never asks aliasEntryOf"
            else if (Regex("""\b$param\b""").findAll(before.replace("super.onNewIntent($param)", "")).any()) {
                problems += "onNewIntent reads the intent first"
            } else if (!body.contains("$param.asPlainLaunch()")) problems += "onNewIntent keeps what an alias carried"
        }
        return problems
    }

    @Test fun everyActivityAnAliasLeadsToDecidesTheIntentFirst() {
        val targets = Regex("""<activity-alias[\s\S]*?android:targetActivity="\.(\w+)"""").findAll(manifest)
            .map { it.groupValues[1] }.toSet()
        assertTrue("the manifest's aliases were not found", targets.isNotEmpty())
        val problems = targets.flatMap { name ->
            readsBeforeTheDoor(File("src/main/java/com/valoser/futacha/$name.kt").readText()).map { "$name: $it" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                val incoming = intent?.takeIf { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }
                if (savedInstanceState == null) receiveSharedAttachment(incoming)
            }

            override fun onNewIntent(intent: Intent) {
                super.onNewIntent(intent)
                receiveSharedAttachment(intent)
            }
        """.trimIndent().prependIndent("    ")
        assertEquals(listOf("onCreate never asks aliasEntryOf", "onNewIntent never asks aliasEntryOf"), readsBeforeTheDoor(earlier))
        val readFirst = """
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                receiveSharedAttachment(intent)
                when (aliasEntryOf(intent?.component?.className, "x", isTaskRoot)) { }
            }

            override fun onNewIntent(sent: Intent) {
                super.onNewIntent(sent)
                receiveSharedAttachment(sent)
                val intent = aliasEntryOf(sent.component?.className, "x", true)
            }
        """.trimIndent().prependIndent("    ")
        assertEquals(listOf("onCreate reads the intent first", "onNewIntent reads the intent first"), readsBeforeTheDoor(readFirst))
        val decidedOnly = """
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                when (aliasEntryOf(intent?.component?.className, "x", isTaskRoot)) { else -> Unit }
            }

            override fun onNewIntent(sent: Intent) {
                super.onNewIntent(sent)
                val kind = aliasEntryOf(sent.component?.className, "x", true)
                receiveSharedAttachment(sent)
            }
        """.trimIndent().prependIndent("    ")
        assertEquals(listOf("onCreate keeps what an alias carried", "onNewIntent keeps what an alias carried"), readsBeforeTheDoor(decidedOnly))
    }
}
