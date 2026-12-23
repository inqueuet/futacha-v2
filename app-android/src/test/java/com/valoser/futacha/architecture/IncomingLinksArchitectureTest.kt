package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every kind of link the app takes from outside is tried when it starts the app and when it arrives while the app is
 * open. The second way was tried for no kind, so a link dropped by `onNewIntent` failed no test. The kinds are the fields
 * of `PendingPlatformDeepLinks`; a new one fails here until the device tests' table has it.
 */
class IncomingLinksArchitectureTest {
    /** Not a link of its own: the post that comes with the thread's. */
    private val withAnother = setOf("threadReadAloudPostId")

    private fun kindsOf(source: String): Set<String> {
        val fields = source.substringAfter("data class PendingPlatformDeepLinks(").substringBefore("\n)")
        return Regex("""\bval\s+(\w+)\s*:\s*String\?""").findAll(fields).map { it.groupValues[1] }.toSet()
    }

    private fun kindsTried(table: String): Set<String> =
        Regex("""(?m)^\s*"(\w+)" to """").findAll(table.substringAfter("INCOMING_LINKS")).map { it.groupValues[1] }.toSet()

    private fun deviceTest(name: String) = TestCode.onDevice.entries.single { it.key.endsWith("/$name.kt") }.value

    @Test fun everyKindOfLinkIsTriedAtAStartAndWhileTheAppIsOpen() {
        val kinds = kindsOf(ProductionCode.files.single { it.nameWithExtension == "PendingPlatformDeepLinks.kt" }.text)
        assertTrue("no kinds read", kinds.size > withAnother.size)
        assertEquals(kinds - withAnother, kindsTried(deviceTest("IncomingLinks")))
        mapOf(
            "MainActivityIncomingIntentInstrumentedTest" to "everyKindOfLinkIsTakenWhenItStartsTheApp",
            "MainActivityExternalTaskInstrumentedTest" to "everyKindOfLinkIsTakenWhileTheAppIsOpen",
        ).forEach { (file, test) ->
            val body = TestCode.functions(deviceTest(file)).single { it.name == test && it.isTest }.body
            assertTrue("$file#$test goes through the table", Regex("""\bINCOMING_LINKS\b""").containsMatchIn(body))
        }
    }

    @Test fun theRuleFindsAKindThatIsNotTried() {
        val source = "internal data class PendingPlatformDeepLinks(\n    val ai: String? = null,\n    /** new */\n    val tile: String? = null\n) {\n    val x: String? get() = null\n}"
        assertEquals(setOf("ai", "tile"), kindsOf(source))
        assertEquals(setOf("ai"), kindsTried("val INCOMING_LINKS = mapOf(\n    \"ai\" to \"futacha://ai\"\n)"))
    }
}
