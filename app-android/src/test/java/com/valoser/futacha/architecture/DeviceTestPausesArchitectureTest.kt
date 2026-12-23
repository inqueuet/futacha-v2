package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Compose test that lets time pass does it with `letTimePass`. The effects of the screen run on the test's clock, which
 * neither `Thread.sleep` nor `waitForIdle` moves past a waiting `delay`: "nothing happened in 2 seconds" was checked after
 * a sleep in which the screen could do nothing, so the check held with the promise broken. What still sleeps is listed
 * with why the time of the device alone is meant (a poll of something outside the screen, a finger's steps).
 */
class DeviceTestPausesArchitectureTest {
    private class Kept(val times: Int, val why: String)

    private val poll = "a poll with an end, of something outside the screen"
    private val finger = "the steps of a finger, in the device's time"
    private val kept = mapOf(
        "LetTimePass.kt" to Kept(1, "the helper itself"),
        "LetTimePassTest.kt" to Kept(2, "the helper's own test: that a sleep moves nothing, and work on another thread"),
        "AndroidInAppUpdateControllerInstrumentedTest.kt" to Kept(1, poll),
        "CompatPostSendOutlivesScreenInstrumentedTest.kt" to Kept(1, poll),
        "CompatPostUpsCancelInstrumentedTest.kt" to Kept(2, poll),
        "CompatSettingsSchemaInstrumentedTest.kt" to Kept(3, "a slow store in a fake; the bars and a notice looked for until they show, with an end"),
        "FrozenModesTalkBackInstrumentedTest.kt" to Kept(1, "the system draws the screen before it is read"),
        "FtutterPostGuidanceInstrumentedTest.kt" to Kept(2, poll),
        "FtutterScrollPersistenceInstrumentedTest.kt" to Kept(1, "the write of a closed screen, on another thread"),
        "FutaberOpenRefreshInstrumentedTest.kt" to Kept(1, poll),
        "FutaberSheetsInstrumentedTest.kt" to Kept(2, poll),
        "FutaberSystemNavigationInstrumentedTest.kt" to Kept(1, finger),
        "FutachaSharedFeaturesInstrumentedTest.kt" to Kept(3, "a slow store in a fake, and polls with an end"),
        "FutachaViewerSwipeTransitionInstrumentedTest.kt" to Kept(2, finger),
        "MainActivitySharedDraftInstrumentedTest.kt" to Kept(2, poll),
        "MediaSaveResultInstrumentedTest.kt" to Kept(2, "the system's folder picker, polled"),
        "SafTreeSaveInstrumentedTest.kt" to Kept(1, "the system's folder picker, polled"),
        "ThreadDrawerBackGestureInstrumentedTest.kt" to Kept(2, finger),
        "ThreadFeedback1442001717InstrumentedTest.kt" to Kept(2, poll),
        "ToshiakiAppIconInstrumentedTest.kt" to Kept(1, poll),
        "VideoSeekNavigationInstrumentedTest.kt" to Kept(2, finger),
        "MemoryRecordInstrumentedTest.kt" to Kept(4, "a measurement of memory, after the garbage collector had time"),
        "AimogeSettingsApproveTest.kt" to Kept(1, "a slow server in a fake"),
        "FutachaDraftQueueMeasureTest.kt" to Kept(1, "a measurement; the test's clock is moved beside it"),
        "KeptAttachmentTest.kt" to Kept(3, poll),
        "ThreadFormStripAfterAttachTest.kt" to Kept(1, poll),
        "FutaberSaveAfterViewerClosedTest.kt" to Kept(1, poll),
        "ActionRecordTest.kt" to Kept(1, "a record of recompositions, which waits for work on other threads"),
        "GestureRecordTest.kt" to Kept(1, "a record of recompositions, which waits for work on other threads"),
        "RecompositionCountTest.kt" to Kept(1, "a record of recompositions, which waits for work on other threads"),
    )

    private val bare = Regex(
        """\b(?:Thread|SystemClock|TimeUnit\.\w+)\.sleep\s*\(|\brunBlocking\s*\{\s*(?:kotlinx\.coroutines\.)?delay\s*\(""" +
            """|assertFalse\s*\([^\n]*\.await\s*\(\s*\d"""
    )

    private fun sleeps(files: Map<String, String>): Map<String, Int> =
        files.filterValues { "androidx.compose.ui.test" in it }
            .map { (path, text) -> path.substringAfterLast('/') to bare.findAll(TestCode.code(text)).count() }
            .filter { it.second > 0 }.toMap()

    @Test fun composeTestsLetTimePassOnBothClocks() {
        assertTrue("no Compose tests read", TestCode.files.values.count { "androidx.compose.ui.test" in it } > 100)
        val found = sleeps(TestCode.files)
        assertEquals(
            "sleeps in Compose tests other than the listed ones (use letTimePass, or say why only the device's time is meant)",
            kept.mapValues { it.value.times }.toSortedMap(), found.toSortedMap()
        )
        assertTrue(kept.values.all { it.why.isNotBlank() })
    }

    @Test fun theRuleFindsTheEarlierWaits() {
        val compose = "import androidx.compose.ui.test.junit4.v2.createComposeRule\n"
        val earlier = mapOf(
            "a/A.kt" to compose + "fun a() { Thread.sleep(2_000); rule.onNodeWithTag(\"notice\").assertDoesNotExist() }",
            "a/B.kt" to compose + "fun b() { android.os.SystemClock.sleep(500) }",
            "a/C.kt" to compose + "fun c() { runBlocking { delay(300) } }",
            "a/D.kt" to compose + "fun d() { assertFalse(asked.await(500, TimeUnit.MILLISECONDS)) }",
            "a/E.kt" to compose + "fun e() { rule.letTimePass(2_000) } // Thread.sleep(2_000)",
            "a/F.kt" to "fun f() { Thread.sleep(1) }",
        )
        assertEquals(mapOf("A.kt" to 1, "B.kt" to 1, "C.kt" to 1, "D.kt" to 1), sleeps(earlier))
    }
}
