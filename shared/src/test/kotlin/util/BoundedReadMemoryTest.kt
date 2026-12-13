package com.valoser.futacha.shared.util

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the shared read promises about memory and threads, checked where it breaks: in a small heap, at the sizes
 * around which an array would grow (not only at the limit), and from a caller's own thread. A read that grew its
 * array by copying, and copied it once more at the end, ran out of memory at 96 MiB in a 192 MiB heap while 100 MiB
 * passed; the end copy ran on the caller's thread, the screen's for an MHT file.
 */
class BoundedReadMemoryTest {
    private val mib = 1024L * 1024L
    private val limit = 100L * mib
    private val sizes = listOf(1L, 8L, 16L, 32L, 64L, 80L, 90L, 96L, 99L, 100L).map { it * mib } + (limit + 1)

    @Test
    fun aSmallHeapReadsOrRefusesEverySizeAroundTheGrowthPoints() {
        for (heapMiB in listOf(128, 192)) {
            val outcomes = probe(heapMiB)
            assertEquals(sizes.size, outcomes.size, "every size was tried in $heapMiB MiB: $outcomes")
            outcomes.forEach { (size, outcome) ->
                when {
                    size > limit -> assertEquals("refused", outcome, "$size bytes in $heapMiB MiB")
                    heapMiB >= 192 -> assertEquals("read", outcome, "$size bytes in $heapMiB MiB")
                    // Read, or refused with the message: never out of memory, never a wrong or failed read.
                    else -> assertTrue(outcome == "read" || outcome == "refused", "$size bytes in $heapMiB MiB: $outcome")
                }
            }
        }
    }

    /**
     * A source of unknown size that gives one byte a time needs no more than one that gives large pieces: it made an
     * array for each byte, and 8 MiB ran out of a 192 MiB heap.
     */
    @Test
    fun aSourceGivingOneByteATimeNeedsNoMoreMemory() {
        val trickled = listOf(1L, 8L, 16L, 32L).map { it * mib }
        val outcomes = probe(192, "trickle", trickled)
        assertEquals(trickled.map { it to "read" }, outcomes)
    }

    /**
     * With memory already in use (48 MiB of 128 MiB held), every size is read or refused with the message, of a told
     * size and of an unknown one: never out of memory. A stream of unknown size checked the memory left only when it
     * joined its pieces at the end, and ran out before (96 MiB).
     */
    @Test
    fun aHeapAlreadyInUseReadsOrRefusesNeverRunsOut() {
        val tried = listOf(8L, 32L, 64L, 80L, 96L).map { it * mib }
        for (mode in listOf("held-told", "held-unknown")) {
            val outcomes = probe(128, mode, tried)
            assertEquals(tried.size, outcomes.size, "every size was tried ($mode): $outcomes")
            outcomes.forEach { (size, outcome) ->
                assertTrue(outcome == "read" || outcome == "refused", "$size bytes ($mode): $outcome")
            }
        }
    }

    /** A stream that keeps giving nothing ends with a failure instead of reading on for ever. */
    @Test
    fun aStreamThatGivesNothingForEverFails() {
        val nothing = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        val failure = runCatching { nothing.readBytesWithin(1024) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException, "failed with $failure")
    }

    @Test
    fun theArrayIsNeverMadeOnTheCallersThread() = runBlocking {
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller-thread") }
        val dispatcher = caller.asCoroutineDispatcher()
        val threads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val real = HeapHeadroom.available
        // Asked just before each array is made: where it is asked, the array is made.
        HeapHeadroom.available = { threads += Thread.currentThread().name; Long.MAX_VALUE }
        try {
            val disk = FaultyFileSystem()
            // Over HeapHeadroom.ALWAYS_FITS_BYTES, so the array is asked for.
            val size = 9 * 1024 * 1024
            disk.writeBytes("told.bin", ByteArray(size)).getOrThrow()
            withContext(dispatcher) {
                assertEquals(size, disk.readBytesWithin("told.bin", 16L * 1024 * 1024).getOrThrow().size)
            }
        } finally {
            HeapHeadroom.available = real
            dispatcher.close()
            caller.shutdownNow()
        }
        assertTrue(threads.isNotEmpty(), "the array was asked for")
        assertTrue(threads.none { it == "caller-thread" }, "made on the caller's thread: $threads")
    }

    private fun probe(heapMiB: Int, mode: String = "file", tried: List<Long> = sizes): List<Pair<Long, String>> {
        val dir = kotlin.io.path.createTempDirectory("bounded-memory").toFile()
        try {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val command = listOf(java, "-Xmx${heapMiB}m", "-cp", System.getProperty("java.class.path"),
                BoundedReadMemoryProbe::class.java.name, dir.path, limit.toString(), mode) + tried.map { it.toString() }
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(5, TimeUnit.MINUTES), "the probe finished")
            return output.lines().mapNotNull { line ->
                line.removePrefix("probe ").takeIf { line.startsWith("probe ") }?.split(' ', limit = 2)
                    ?.let { it[0].toLong() to it[1] }
            }.also { assertTrue(it.isNotEmpty(), "probe output:\n$output") }
        } finally {
            dir.deleteRecursively()
        }
    }
}

/**
 * Runs in the child JVM: reads each size once and prints "probe <size> read|refused|OOM|failed ...". Mode "file" reads a
 * file of that size; "trickle" reads a stream of unknown size that gives one byte a time.
 */
object BoundedReadMemoryProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args[0])
        val limit = args[1].toLong()
        if (args[2] == "trickle") return trickle(limit, args.drop(3).map { it.toLong() })
        if (args[2].startsWith("held-")) return held(dir, limit, args[2] == "held-unknown", args.drop(3).map { it.toLong() })
        val fs = JvmFileSystem(dir)
        for (size in args.drop(3).map { it.toLong() }) {
            val name = "f$size.bin"
            RandomAccessFile(File(dir, name), "rw").use { it.setLength(size) }
            val outcome = try {
                runBlocking { fs.readBytesWithin(name, limit) }.fold(
                    { bytes -> if (bytes.size.toLong() == size) "read" else "wrong ${bytes.size}" },
                    { failure ->
                        when (failure) {
                            is OutOfMemoryError -> "OOM"
                            is NotEnoughMemoryException, is ReadLimitExceededException -> "refused"
                            else -> "failed $failure"
                        }
                    },
                )
            } catch (_: OutOfMemoryError) {
                "OOM"
            }
            File(dir, name).delete()
            println("probe $size $outcome")
            System.gc()
        }
    }

    /** Memory the app already uses, kept reachable while the reads run. */
    @JvmStatic
    var inUse: ByteArray? = null

    private fun held(dir: File, limit: Long, unknownSize: Boolean, sizes: List<Long>) {
        inUse = ByteArray(48 * 1024 * 1024)
        val fs = JvmFileSystem(dir)
        for (size in sizes) {
            val outcome = try {
                val bytes = if (unknownSize) {
                    // A stream of unknown size in 64 KiB pieces, as a download without a length gives.
                    object : java.io.InputStream() {
                        var left = size
                        override fun read(): Int = if (left-- > 0) 0 else -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (left <= 0) return -1
                            val count = minOf(len.toLong(), left, 64L * 1024).toInt()
                            left -= count
                            return count
                        }
                    }.readBytesWithin(limit)
                } else {
                    val name = "f$size.bin"
                    RandomAccessFile(File(dir, name), "rw").use { it.setLength(size) }
                    try {
                        runBlocking { fs.readBytesWithin(name, limit) }.getOrThrow()
                    } finally {
                        File(dir, name).delete()
                    }
                }
                if (bytes.size.toLong() == size) "read" else "wrong ${bytes.size}"
            } catch (oom: OutOfMemoryError) {
                // Where it ran out, so a failure says which array the check let through.
                "OOM at " + oom.stackTrace.take(4).joinToString(" < ") { "${it.methodName}:${it.lineNumber}" }
            } catch (failure: Exception) {
                if (failure is NotEnoughMemoryException) "refused" else "failed $failure"
            }
            println("probe $size $outcome")
            System.gc()
        }
        println("held ${inUse?.size}")
    }

    private fun trickle(limit: Long, sizes: List<Long>) {
        for (size in sizes) {
            val source = object : java.io.InputStream() {
                var left = size
                override fun read(): Int = if (left-- > 0) 0 else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left <= 0) return -1
                    if (len == 0) return 0
                    b[off] = 0
                    left--
                    return 1
                }
            }
            val outcome = try {
                val bytes = source.readBytesWithin(limit)
                if (bytes.size.toLong() == size) "read" else "wrong ${bytes.size}"
            } catch (_: OutOfMemoryError) {
                "OOM"
            } catch (failure: Exception) {
                if (failure is NotEnoughMemoryException) "refused" else "failed $failure"
            }
            println("probe $size $outcome")
            System.gc()
        }
    }
}
