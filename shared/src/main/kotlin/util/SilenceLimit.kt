package com.valoser.futacha.shared.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What a fetch-and-read did last, for the limit it runs under ([withSilenceLimitOrNull]). A limit on the whole time of a
 * fetch counted the phone's own parsing too: a page of 1000 replies that had arrived was given up as "not answered" on a
 * slow phone, the more often the longer the thread. This one runs out only while nothing arrives and nothing is parsed.
 *
 * Told by the bytes and headers of every request (`OkHttpFutachaHttp`), by every run, and wait for a turn, on the parsing
 * threads ([AppDispatchers.parsing]), and by the save of one picture, whose bytes come from the original store. What it is told reaches the limits around it.
 */
internal class SilenceLimit(private val outer: SilenceLimit?) : AbstractCoroutineContextElement(SilenceLimit) {
    companion object Key : CoroutineContext.Key<SilenceLimit>

    private data class Activity(val heard: Long, val working: Int)

    private val activity = MutableStateFlow(Activity(heard = 0L, working = 0))

    /** Something arrived: headers, or bytes of a body. From any thread; never blocks. */
    fun heard() {
        activity.update { it.copy(heard = it.heard + 1) }
        outer?.heard()
    }

    fun workStarts() {
        activity.update { Activity(it.heard + 1, it.working + 1) }
        outer?.workStarts()
    }

    fun workEnds() {
        activity.update { Activity(it.heard + 1, it.working - 1) }
        outer?.workEnds()
    }

    /** Returns once nothing arrived and nothing was parsed for [limitMillis] on end. */
    suspend fun awaitSilence(limitMillis: Long) {
        while (true) {
            val last = activity.value
            if (last.working > 0) {
                val _ = activity.first { it.working == 0 }
                continue
            }
            val _ = withTimeoutOrNull(limitMillis) { activity.first { it != last } } ?: return
        }
    }
}

/**
 * [block], given up (null) once it has been silent for [limitMillis]: no byte arrived and nothing was parsed. A page
 * that keeps arriving, or that this phone takes long to parse, is never given up. For every limit on work that fetches a
 * page and reads it; `SilenceLimitArchitectureTest` keeps the limits on the whole time (`withTimeout`) out of it.
 *
 * The whole time is not limited here: a body has its own total ([withinTimeFromTheCall] in the response readers) and
 * size limits, so it ends. A cancel of the caller stays a cancel; only this limit's own end is null.
 */
internal suspend fun <T> withSilenceLimitOrNull(limitMillis: Long, block: suspend CoroutineScope.() -> T): T? {
    require(limitMillis > 0) { "limitMillis must be positive" }
    val limit = SilenceLimit(currentCoroutineContext()[SilenceLimit])
    val ranOut = AtomicBoolean(false)
    return try {
        withContext(limit) {
            val work = this
            // The watch runs without the limit in its context: on the parsing threads its own turns would count as work,
            // and it would never see a silence. It is no child of the work, which would then wait for one more turn of the
            // caller's thread to see it end (on a screen, one more frame, and one more drawing of the whole list): it is
            // cancelled below however the work ends, and holds nothing.
            val watch = CoroutineScope(coroutineContext.minusKey(SilenceLimit) + Job()).launch(start = CoroutineStart.UNDISPATCHED) {
                limit.awaitSilence(limitMillis)
                ranOut.set(true)
                work.coroutineContext[Job]?.cancel(CancellationException("Silent for $limitMillis ms"))
            }
            try {
                block()
            } finally {
                watch.cancel()
            }
        }
    } catch (ended: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (ranOut.get()) null else throw ended
    }
}

/** Nothing arrived and nothing was parsed for the whole of a limit: the other side does not answer. */
internal class SilenceLimitException(limitMillis: Long) : okio.IOException("timeout: silent for $limitMillis ms")

/**
 * [withSilenceLimitOrNull] whose end is a failure ([SilenceLimitException]), never a cancel. The end of a time limit
 * inside [block] is one too, as it was under `withTimeout`: it comes as a cancellation, and a caller that lets those go on
 * would stay loading for ever. A cancel of the caller stays a cancel.
 */
internal suspend fun <T> withSilenceLimit(limitMillis: Long, block: suspend CoroutineScope.() -> T): T =
    try {
        withSilenceLimitOrNull(limitMillis) { Answered(block()) }
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        null
    }.let { it ?: throw SilenceLimitException(limitMillis) }.value

/** An answer that may be null itself, told from the limit's null. */
private class Answered<T>(val value: T)

/** [threads], telling the limit a coroutine runs under of every turn it waits for or takes on them ([SilenceLimit]). */
internal class CountedWorkDispatcher(private val threads: CoroutineDispatcher) : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = threads.isDispatchNeeded(context)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val limit = context[SilenceLimit] ?: return threads.dispatch(context, block)
        limit.workStarts()
        threads.dispatch(context) {
            try {
                block.run()
            } finally {
                limit.workEnds()
            }
        }
    }

    override fun toString(): String = "CountedWorkDispatcher($threads)"
}
