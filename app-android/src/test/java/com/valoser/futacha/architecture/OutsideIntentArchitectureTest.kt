package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What another app sends is read so that nothing in it can stop the app or point it at another host.
 *
 * 1. Every read of an intent's extras sits inside a `runCatching {` or a `try {` opened a few lines above: an extra
 *    holding a class this app does not have throws while it is unparcelled, and an uncaught one stops the app.
 * 2. Every way an outside intent becomes a thread link (the link itself, a shared text) passes
 *    `incomingLinkNamesOnlyItsHost`: Android's Uri and OkHttp read `https://evil.example\@may.2chan.net/` differently.
 *
 * What the launcher sends (the static shortcuts, the continue-reading shortcut) comes through the same entry as any
 * other app and cannot be told apart from it; those links only open a screen after the app lock, so they stay open.
 */
class OutsideIntentArchitectureTest {
    /** An intent's typed extras (`getStringExtra(`, with or without a receiver); Coil's `request.getExtra(` is not one. */
    private val extraRead = Regex("""\bget[A-Z]\w*Extra\(""")

    /**
     * Places that read extras outside a catch on purpose: the benchmark receivers need the DUMP permission (only the
     * shell sends to them); the debug
     * build's test components are not exported, so only the app's own instrumented tests start them
     * ([theDebugTestComponentsAreNotExported] keeps that true).
     */
    private val allowed = setOf(
        "BenchmarkFixtureReceiver.kt",
        "BenchmarkWatchAlertReceiver.kt",
        "CompatibilitySnapshotCrashTestService.kt",
        "MigrationKillTestService.kt",
        "ProfileActivityResultGateTestActivities.kt",
        "ProfileSwitchCrashTestService.kt",
    )

    @Test fun theDebugTestComponentsAreNotExported() {
        val manifest = java.io.File("src/debug/AndroidManifest.xml").readText()
        val exported = Regex("""android:exported="(\w+)"""").findAll(manifest).map { it.groupValues[1] }.toList()
        assertTrue("the debug manifest declares its components", exported.isNotEmpty())
        assertEquals("every debug component stays private to the app", setOf("false"), exported.toSet())
    }

    @Test fun everyExtraFromAnotherAppIsReadInsideACatch() {
        val uncaught = ProductionCode.files.filter { it.nameWithExtension !in allowed }.flatMap { file ->
            val lines = file.text.lines()
            lines.indices.filter { extraRead.containsMatchIn(lines[it]) && !caught(lines, it) }.map { "${file.nameWithExtension}:${it + 1}" }
        }
        assertEquals("Read inside runCatching { or try {: $uncaught", emptyList<String>(), uncaught)
    }

    @Test fun everyThreadLinkFromOutsidePassesTheHostCheck() {
        val main = java.io.File("src/main/java/com/valoser/futacha/MainActivity.kt").readText()
        listOf("private fun Intent.futabaThreadDeepLinkOrNull()", "private fun Intent.sharedThreadTextOrNull()").forEach { head ->
            val body = main.substringAfter(head).substringBefore("\n    }\n")
            assertTrue("$head checks the host part", body.contains("incomingLinkNamesOnlyItsHost"))
        }
    }

    @Test fun theExtraRuleFindsAnUncaughtRead() {
        val lines = """
            val text = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            val ok = runCatching { getStringExtra("a") }.getOrNull()
        """.trimIndent().lines()
        assertEquals(listOf(0), lines.indices.filter { extraRead.containsMatchIn(lines[it]) && !caught(lines, it) })
    }

    private fun caught(lines: List<String>, index: Int): Boolean =
        (maxOf(0, index - CATCH_LOOKBACK_LINES)..index).any { lines[it].contains("runCatching {") || lines[it].contains("try {") }

    private companion object {
        const val CATCH_LOOKBACK_LINES = 4
    }
}
