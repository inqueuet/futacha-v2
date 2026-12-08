package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RetainedCrashLogTest {
    private val crash = "10-02 10:00:00.000 E/AndroidRuntime( 123): FATAL EXCEPTION: main"

    @Test
    fun uidFilteredCommandIsUsedWhenSupported() {
        val commands = mutableListOf<List<String>>()
        val result = readRetainedCrashLog(10123) { command ->
            commands += command
            LogcatRun(0, crash)
        }
        assertEquals(crash, result)
        assertEquals(1, commands.size)
        assertTrue("--uid=10123" in commands.single())
    }

    @Test
    fun rejectedUidOptionFallsBackToTheUnfilteredCrashBuffer() {
        val commands = mutableListOf<List<String>>()
        val result = readRetainedCrashLog(10123) { command ->
            commands += command
            if (command.any { it.startsWith("--uid") }) {
                LogcatRun(1, "")
            } else {
                LogcatRun(0, crash)
            }
        }
        // Before the fallback the crash of an old Android version was never collected.
        assertEquals(crash, result)
        assertEquals(listOf("logcat", "-b", "crash", "-d", "-v", "time", "-t", "500", "*:E"), commands.last())
    }

    @Test
    fun usageTextPrintedForTheUnknownOptionIsNotStoredAsACrash() {
        val result = readRetainedCrashLog(10123) { command ->
            if (command.any { it.startsWith("--uid") }) {
                LogcatRun(0, "logcat: unrecognized option '--uid=10123'\nUsage: logcat [options] [filterspecs]")
            } else {
                LogcatRun(0, crash)
            }
        }
        assertEquals(crash, result)
    }

    @Test
    fun failedOrUnavailableLogcatYieldsNothing() {
        assertEquals("", readRetainedCrashLog(10123) { null })
        assertEquals("", readRetainedCrashLog(10123) { LogcatRun(1, "error") })
    }

    // Phase 11 audit: when starting the command used the whole time up, join(0) waited for the output for ever.
    @org.junit.Test(timeout = 20_000)
    fun aCommandWhoseStartUsedUpTheDeadlineIsNotWaitedFor() {
        val started = System.nanoTime()
        val run = runCommandWithDeadline({
            Thread.sleep(300)
            ProcessBuilder("sh", "-c", "echo one; sleep 30").start()
        }, 100, 10)
        org.junit.Assert.assertNull(run)
        org.junit.Assert.assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    // Audit 96: the 5 s limit started only after the whole output was read; a command that stopped printing hung.
    @org.junit.Test
    fun aCommandThatStopsPrintingIsEndedAtTheDeadline() {
        val started = System.nanoTime()
        val run = runCommandWithDeadline({ ProcessBuilder("sh", "-c", "echo one; sleep 30").start() }, 500, 10)
        org.junit.Assert.assertNull(run)
        org.junit.Assert.assertTrue(System.nanoTime() - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(10))
        val done = runCommandWithDeadline({ ProcessBuilder("sh", "-c", "echo a; echo b; echo c").start() }, 5_000, 2)
        org.junit.Assert.assertEquals(0, done?.exitCode)
        org.junit.Assert.assertEquals("a\nb", done?.output)
    }
}
