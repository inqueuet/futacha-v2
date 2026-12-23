package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.repository.SweptIndexJson
import com.valoser.futacha.shared.repository.SweptSavedThreadIndex
import com.valoser.futacha.shared.repository.WatchedSavedThreadCleanups
import com.valoser.futacha.shared.repository.stepsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The ways [DisturbedRuns] disturbs a whole piece of work at one of its file calls. */
internal enum class WorkFault {
    /** The call fails; a write in place or a delete of a tree is cut. */
    Fails,

    /** It fails, and so does one of the calls right after it (what the first failure started). */
    FailsTwice,

    /** The call does its work and answers a failure. A call that only reads has nothing to have worked. */
    WorksAndFails,

    /** The work is cancelled just before the call, which then does nothing. */
    CancelledBefore,

    /** The call does its work and its answer is lost to the cancel. */
    CancelledWhile,

    /** The process is killed at the call. */
    Dies,
}

/** One disturbed run, after the next start of the app ended the writes that were left. */
internal class AfterARun<S, T>(
    val fs: FaultyFileSystem,
    val seeded: S,
    /** What the work answered; null when it was cancelled or killed before it did. */
    val answer: Result<T>?,
    val fault: WorkFault,
    /**
     * Whether a replace was past its commit without its name when the work ended: told as failed, it is put under the name
     * by the next start (done before the check).
     */
    val finishedLater: Boolean = false,
)

/**
 * A whole piece of work that writes several files, run again and again on a disk of its own ([FaultyFileSystem]) with
 * each of its calls disturbed in each way asked for. What is then on the disk is for the caller to check. Every failing
 * case is gathered, so one run tells all of them.
 *
 * The runs go side by side where [parallel] allows it: a save waits a second before it asks for a picture again, and
 * one after the other they would take minutes. Each run is given a number of its own for what the process shares (a
 * lock's key); an index in tables is one for all of them, so there [parallel] is 1.
 */
internal class DisturbedRuns(
    private val index: SweptSavedThreadIndex = SweptIndexJson(),
    private val parallel: Int = 1,
    /** Whether a write is cut in every way at every call, or in one of them in turn. */
    private val everyCut: Boolean = true,
    /** Whether the work keeps an index of saved threads, which a good run must have written. */
    private val writesTheIndex: Boolean = true,
) {
    private class Case(val number: Int, val fault: WorkFault, val first: Int, val second: Int, val cut: FaultyFileSystem.Cut) {
        val where = "$fault at $first${if (second != first) " and $second" else ""} (cut: $cut)"

        fun on(fs: FaultyFileSystem) {
            fs.cut = cut
            fs.cutDelete = FaultyFileSystem.CutDelete.entries[(first + second) % 2]
            when (fault) {
                WorkFault.Fails -> fs.failAt = first
                WorkFault.FailsTwice -> { fs.failAt = first; fs.failAlsoAt = second }
                WorkFault.WorksAndFails -> fs.failAfterAt = first
                WorkFault.CancelledBefore, WorkFault.CancelledWhile -> {
                    fs.cancelAt = first
                    fs.cancelLosesAnswer = fault == WorkFault.CancelledWhile
                }
                WorkFault.Dies -> fs.dieAt = first
            }
        }

        fun metBy(fs: FaultyFileSystem) = when (fault) {
            WorkFault.Fails -> fs.failedOwnStep
            WorkFault.FailsTwice -> fs.failedAgain
            WorkFault.WorksAndFails -> FaultyFileSystem.Kind.FailedAfter in fs.faultsMade
            WorkFault.CancelledBefore, WorkFault.CancelledWhile -> fs.cancelled
            WorkFault.Dies -> fs.dead
        }
    }

    /**
     * [seed] prepares the disk of the run it is given the number of, [work] is what is disturbed, [check] looks at what
     * is left. Returns every answer met, so a caller can ask that some run still ended well.
     */
    fun <S, T> sweep(
        faults: Set<WorkFault>,
        seed: suspend (FaultyFileSystem, Int) -> S,
        work: suspend (FaultyFileSystem, S) -> Result<T>,
        check: suspend (AfterARun<S, T>) -> Unit,
    ): Set<Boolean?> = WatchedSavedThreadCleanups().use { cleanups -> runBlocking { sweepWith(cleanups, faults, seed, work, check) } }

    private suspend fun <S, T> sweepWith(
        cleanups: WatchedSavedThreadCleanups,
        faults: Set<WorkFault>,
        seed: suspend (FaultyFileSystem, Int) -> S,
        work: suspend (FaultyFileSystem, S) -> Result<T>,
        check: suspend (AfterARun<S, T>) -> Unit,
    ): Set<Boolean?> {
        suspend fun start(number: Int): Pair<FaultyFileSystem, S> {
            val fs = FaultyFileSystem()
            index.startRun(stepsOf(fs))
            val seeded = seed(fs, number)
            fs.resetCounting()
            return fs to seeded
        }
        val (probe, probed) = start(0)
        val good = work(probe, probed)
        // What it left running (the clean-up of a replaced folder) is part of the steps, and over before they are read.
        cleanups.awaitAll()
        val steps = probe.steps
        good.getOrThrow()
        if (writesTheIndex) index.checkReached(probe.log.toList())
        assertTrue(steps > 10, "the work made $steps file calls: ${probe.log}")
        probe.resetCounting()
        // Undisturbed, the work passes the check too: else every case below would fail for the same reason.
        check(AfterARun(probe, probed, good, WorkFault.Fails))

        val made = ConcurrentHashMap<WorkFault, Int>()
        val answers = ConcurrentHashMap.newKeySet<String>()
        val failures = Collections.synchronizedList(mutableListOf<Pair<Case, Throwable>>())
        suspend fun run(case: Case) {
            val (fs, seeded) = start(case.number)
            case.on(fs)
            var answer: Result<T>? = null
            coroutineScope {
                val running = async(start = CoroutineStart.LAZY) {
                    try {
                        answer = work(fs, seeded)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (@Suppress("TooGenericExceptionCaught") death: Throwable) {
                        if (!fs.dead) throw death
                    }
                }
                fs.cancelJob = running
                try {
                    running.await()
                } catch (_: CancellationException) {
                    // Cancelled as asked; the disk is what is checked.
                }
            }
            // What the work left running ends with it: on a disk already restarted it would meet the kill again.
            cleanups.awaitAll()
            val log = fs.log.toList()
            if (case.metBy(fs)) { val _ = made.merge(case.fault, 1, Int::plus) }
            if (case.fault == WorkFault.Dies) {
                answer = null
                fs.restart()
                index.startProcess()
            }
            fs.resetCounting()
            val told = answer
            answers += "${told?.isSuccess}"
            try {
                val finishedLater = fs.writeJournalEntries().any { it.entry.state != WriteState.Writing }
                fs.finishInterruptedWrites()
                check(AfterARun(fs, seeded, told, case.fault, finishedLater))
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                failures += case to AssertionError("${case.where}: ${failure.message}; answered $told; steps:\n  ${log.joinToString("\n  ")}", failure)
            }
        }

        val cases = cases(faults, steps)
        if (parallel == 1) cases.forEach { run(it) } else {
            val some = Dispatchers.IO.limitedParallelism(parallel)
            for (group in cases.chunked(parallel)) coroutineScope { group.map { async(some) { run(it) } }.awaitAll() }
        }
        if (failures.isNotEmpty()) {
            val all = failures.sortedBy { it.first.number }
            throw AssertionError(
                "${all.size} of ${cases.size} runs of $steps calls failed: ${all.joinToString { it.first.where }}\nThe first:\n${all.first().second.message}",
                all.first().second
            )
        }
        assertEquals(faults, made.keys.toSet(), "every fault was made: $made")
        return answers.mapTo(mutableSetOf()) { it.toBooleanStrictOrNull() }
    }

    private fun cases(faults: Set<WorkFault>, steps: Int): List<Case> = buildList {
        val cuts = FaultyFileSystem.Cut.entries
        for (fault in faults) for (first in 1..steps) {
            for (second in if (fault == WorkFault.FailsTwice) (first + 1)..(first + SECOND_WITHIN) else first..first) {
                val every = everyCut && (fault == WorkFault.Fails || fault == WorkFault.Dies)
                for (cut in if (every) cuts else listOf(cuts[(first + second) % cuts.size])) add(Case(size + 1, fault, first, second, cut))
            }
        }
    }

    private companion object {
        /** How far after the first failure the second one is put: what a failure starts follows it at once. */
        const val SECOND_WITHIN = 6
    }
}
