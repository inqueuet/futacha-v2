package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Phase 14 11-D4: what the next start records about how the previous process ended (API 30+). */
class AndroidExitReasonLogTest {
    private val main = "com.valoser.futacha"
    private fun record(time: Long, reason: Int, process: String = main, description: String? = "d$time", trace: String? = null) =
        ExitReasonRecord(time, reason, status = 0, importance = 100, processName = process, description = description, trace = { trace })

    @Test fun keepsCrashesAndAnrsOfThisProcessAfterTheMarkerOldestFirst() {
        val (text, newest) = exitReasonLogText(
            listOf(
                record(30, EXIT_REASON_ANR, trace = "\"main\" prio=5\n  at a.b(C.kt:1)"),
                record(10, EXIT_REASON_CRASH),
                record(20, EXIT_REASON_CRASH, process = "$main:ai"),
                record(5, EXIT_REASON_CRASH_NATIVE),
            ),
            processName = main,
            lastSeen = 5,
        )
        assertEquals(
            "前回の終了: reason=CRASH status=0 importance=100 time=10 description=d10\n" +
                "前回の終了: reason=ANR status=0 importance=100 time=30 description=d30\n" +
                "\"main\" prio=5\n  at a.b(C.kt:1)\n",
            text,
        )
        assertEquals(30, newest)
    }

    @Test fun ordinaryEndsAreSeenButNotRecorded() {
        // 10 = USER_REQUESTED, 1 = EXIT_SELF: the marker still moves past them.
        val (text, newest) = exitReasonLogText(listOf(record(40, 10), record(41, 1)), main, lastSeen = 0)
        assertEquals("", text)
        assertEquals(41, newest)
    }

    @Test fun nothingNewKeepsTheMarker() {
        val (text, newest) = exitReasonLogText(listOf(record(3, EXIT_REASON_CRASH)), main, lastSeen = 3)
        assertEquals("", text)
        assertEquals(3, newest)
    }

    @Test fun anAnrTraceIsCutToItsHead() {
        val trace = (1..1_000).joinToString("\n") { "line $it" }
        val (text, _) = exitReasonLogText(listOf(record(7, EXIT_REASON_ANR, trace = trace)), main, lastSeen = 0)
        assertTrue(text.contains("line $EXIT_TRACE_MAX_LINES\n"))
        assertFalse(text.contains("line ${EXIT_TRACE_MAX_LINES + 1}"))
    }

    @Test fun lowMemoryAndResourceKillsAreRecorded() {
        val (text, _) = exitReasonLogText(
            listOf(record(1, EXIT_REASON_LOW_MEMORY), record(2, EXIT_REASON_EXCESSIVE_RESOURCE_USAGE), record(3, EXIT_REASON_INITIALIZATION_FAILURE)),
            main, lastSeen = 0,
        )
        assertEquals(listOf("LOW_MEMORY", "EXCESSIVE_RESOURCE_USAGE", "INITIALIZATION_FAILURE"),
            Regex("reason=(\\w+)").findAll(text).map { it.groupValues[1] }.toList())
    }

    @Test fun theUncaughtExceptionTextReadsLikeTheSystems() {
        assertEquals("FATAL EXCEPTION: main\njava.lang.IllegalStateException: x\n\tat a.b(C.kt:1)",
            uncaughtExceptionLogText("main", "java.lang.IllegalStateException: x\n\tat a.b(C.kt:1)"))
    }

    @Test fun eachProcessHasItsOwnMarker() {
        assertEquals("persistent_exit_reason_last_com.valoser.futacha", exitMarkerFileName(main))
        assertEquals("persistent_exit_reason_last_com.valoser.futacha_ai", exitMarkerFileName("$main:ai"))
    }
}
