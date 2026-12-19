package com.valoser.futacha.shared.util

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The persistent log is written by two processes of the app (the main one and `:ai`): its size check, its start again
 * and its append are one step under a file lock both take. Another process is played by a child JVM holding that lock.
 */
class SharedLogFileLockTest {
    private val dir = Files.createTempDirectory("shared-log").toFile()
    private val log = File(dir, "error_log.txt")

    @Test fun anAppendWaitsForTheOtherProcessHoldingTheLog() {
        log.writeText("before\n")
        val holder = SharedLogLockHolder.start(log, holdMillis = 1_500)
        try {
            val started = System.nanoTime()
            appendRotatingLog(log, "mine\n", maxBytes = 1_000)
            val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("waited $waited ms for the other process", waited >= 1_000)
            assertEquals("before\nother\nmine\n", log.readText())
        } finally {
            holder.destroyForcibly()
        }
    }

    @Test fun aLogOverItsSizeStartsAgainWithTheNewLines() {
        log.writeText("x".repeat(1_001))
        appendRotatingLog(log, "fresh\n", maxBytes = 1_000)
        assertEquals("fresh\n", log.readText())
        appendRotatingLog(log, "next\n", maxBytes = 1_000)
        assertEquals("fresh\nnext\n", log.readText())
    }

    @Test fun theLockMakesItsFolder() {
        val nested = File(dir, "a/b/error_log.txt")
        appendRotatingLog(nested, "one\n")
        assertEquals("one\n", nested.readText())
    }
}

/** A second process of the app: holds the log's lock, appends a line under it, and lets go after a while. */
object SharedLogLockHolder {
    fun start(log: File, holdMillis: Long): Process {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(
            java, "-cp", System.getProperty("java.class.path"), SharedLogLockHolder::class.java.name, log.path, holdMillis.toString(),
        ).redirectErrorStream(true).start()
        val line = process.inputStream.bufferedReader().readLine()
        check(line == "held") { "the holder did not take the lock: $line" }
        return process
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val log = File(args[0])
        RandomAccessFile(File(log.parentFile, log.name + PERSISTENT_LOG_LOCK_SUFFIX), "rw").use { lockFile ->
            lockFile.channel.lock().use {
                println("held")
                System.out.flush()
                Thread.sleep(args[1].toLong())
                log.appendText("other\n")
            }
        }
    }
}
