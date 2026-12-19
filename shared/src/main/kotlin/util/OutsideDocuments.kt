@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import kotlinx.coroutines.withTimeoutOrNull
import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.cancellation.CancellationException

/**
 * Work on a document another app serves (a picked file, a shared item, another app's table), done so that the one who
 * waits for it is never held by that app. A query, an open or a read on a slow or stuck provider is a blocking call
 * that a coroutine's timeout or cancellation cannot stop: a picker read waited on it well past its 30 seconds.
 *
 * What it promises (OutsideDocumentsTest checks each):
 * Two forms: [outsideCall] (the caller does not wait for the work to end) and [outsideWork] (it does, for work that must
 * not overlap the next). In [outsideCall]:
 * - **Time**: the caller returns as soon as it is cancelled (a timeout, a newer pick, a screen closing), however long
 *   the other app takes. The work runs on a worker of its own on the IO dispatcher; the caller only waits for its
 *   answer.
 * - **Stopping**: on cancellation the query and the open are told to stop ([CancellationSignal]), what the work opened is
 *   closed (on Android this also ends a read under way), and the worker is cancelled and interrupted.
 * - **Late results**: an answer that comes after the caller went is given to `release` (a made file is closed), never
 *   to the caller.
 * - **Thread**: nothing is queried or read on the caller's thread.
 * - **Memory**: a worker left behind holds what it read until it ends; at most the limit of the read it was doing,
 *   and each piece is checked against the free memory first. With the cap below, at most
 *   [MAX_OUTSIDE_CALLS_IN_FLIGHT] such reads at once.
 * - **Failures**: the work's exception reaches the caller as it is; cancellation is rethrown.
 *
 * In both forms:
 * - **Cancel never blocks**: a cancel only marks the call; telling the other app to stop and closing what is open run on
 *   a thread of their own, since a close on a slow provider waits for it (a cancel from the main thread froze the screen
 *   for as long as the close took). Each thing opened is closed once.
 * - **No pile-up**: calls whose worker has not returned (a stuck app ignoring the stop) are counted until it really
 *   returns. Past [MAX_OUTSIDE_CALLS_IN_FLIGHT] a new call fails at once with [OutsideAppNotAnsweringException] instead
 *   of adding threads; the workers run on threads of their own, never the shared IO pool the rest of the app waits on.
 */
class OutsideCall internal constructor(private val settled: () -> Unit) {
    /** Given to every query and open of this call: cancelled when the caller is. */
    val signal = CancellationSignal()
    private val opened = ConcurrentLinkedQueue<Closeable>()
    private val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The work, and the closer once there is one: the call's place is given back when both have ended, once. A call
     * that has ended (0) never holds again: a cancel that comes after the work ended has nothing to stop (a late cancel
     * brought an ended call back and gave its place back twice, until the count went below 0 and the cap was gone).
     */
    private val holds = java.util.concurrent.atomic.AtomicInteger(1)

    /** [closeable] is closed when the caller is cancelled (at once, on this thread, when it already is). */
    fun <C : Closeable> closeOnCancel(closeable: C): C {
        opened += closeable
        if (cancelled.get()) closeAll()
        return closeable
    }

    /** Returns at once: the stop and the closing run on a thread of their own. A second cancel does nothing. */
    internal fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        // Held by the closer only while the call is still held; an ended call is not brought back.
        while (true) {
            val n = holds.get()
            if (n == 0) return
            if (holds.compareAndSet(n, n + 1)) break
        }
        val closer = outsideThreads.launch {
            val _ = runCatching { signal.cancel() }
            closeAll()
        }
        // Once, whether the closer ran, failed, or was never started (a refused thread).
        val _ = closer.invokeOnCompletion { release() }
    }

    /** One holder has ended (the work, or the closer): each releases once; the place is given back at 0, once. */
    internal fun release() {
        while (true) {
            val n = holds.get()
            // More releases than holders would be a fault of this file: counted for the tests, never taken from the
            // count of places.
            if (n == 0) {
                outsideOverReleases.incrementAndGet()
                return
            }
            if (holds.compareAndSet(n, n - 1)) {
                if (n == 1) settled()
                return
            }
        }
    }

    private fun closeAll() {
        while (true) {
            val next = opened.poll() ?: return
            // Closed only to stop a read under way; a failure to close changes nothing for the caller, who has gone.
            val _ = runCatching { next.close() }
        }
    }

    /** The document's type as its provider tells it (null when it tells none). Blocking, and no signal stops it. */
    fun type(resolver: ContentResolver, uri: Uri): String? = resolver.getType(uri)

    /** The rows [read] makes of a query on [uri] (null when the provider gives no cursor). Blocking. */
    fun <T> query(resolver: ContentResolver, uri: Uri, projection: Array<String>?, sortOrder: String? = null, read: (Cursor) -> T): T? =
        resolver.query(uri, projection, null, null, sortOrder, signal)?.use(read)

    /** What [read] makes of the document's bytes (null when the provider gives nothing). Blocking. */
    fun <T> read(resolver: ContentResolver, uri: Uri, read: (InputStream) -> T): T? =
        resolver.openAssetFileDescriptor(uri, "r", signal)?.let(::closeOnCancel)?.use { it.createInputStream().use(read) }

    /** An open stream of the document, closed when the caller is cancelled; the work closes it when done. Blocking. */
    fun open(resolver: ContentResolver, uri: Uri): InputStream? =
        resolver.openAssetFileDescriptor(uri, "r", signal)?.createInputStream()?.let(::closeOnCancel)

    /** The document's asset descriptor, closed when the caller is cancelled; the work closes it when done. Blocking. */
    fun openAsset(resolver: ContentResolver, uri: Uri): android.content.res.AssetFileDescriptor? =
        resolver.openAssetFileDescriptor(uri, "r", signal)?.let(::closeOnCancel)

    /** What [use] makes of the document's descriptor (null when the provider gives none). Blocking. */
    fun <T> descriptor(resolver: ContentResolver, uri: Uri, use: (ParcelFileDescriptor) -> T): T? =
        resolver.openFileDescriptor(uri, "r", signal)?.let(::closeOnCancel)?.use(use)
}

/**
 * [work] in the caller's own coroutine (every failure as a failed [Result], cancellation rethrown), for work that must
 * have ended before the caller goes on (an import that is one
 * at a time: a worker left behind would still write while the next began). Cancelling the caller still tells the
 * provider to stop and closes what was opened, which on Android ends a read under way; the caller waits for the work
 * to see it. Use [outsideCall] where the answer may simply be dropped.
 */
suspend fun <T> outsideWork(work: suspend OutsideCall.() -> T): Result<T> =
    runSuspendCatchingPreservingCancellation { outsideWorkOrThrow(work) }

private suspend fun <T> outsideWorkOrThrow(work: suspend OutsideCall.() -> T): T {
    val call = takeOutsideCall()
    val ended = java.util.concurrent.atomic.AtomicBoolean(false)
    return kotlinx.coroutines.coroutineScope {
        val bridge = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                if (!ended.get()) call.cancel()
            }
        }
        try {
            call.work()
        } finally {
            ended.set(true)
            bridge.cancel()
            call.release()
        }
    }
}

/** How long [outsideType] waits for another app to tell a document's type. */
const val OUTSIDE_TYPE_WAIT_MILLIS = 5_000L

/**
 * The type another app's provider tells for [uri], asked on a worker of its own ([outsideCall]): null when it tells
 * none, fails, or has not answered within [waitMillis], counted from this call. getType has no form that can be stopped,
 * so an app that never answers keeps its worker, and its place among [MAX_OUTSIDE_CALLS_IN_FLIGHT], until it does; the
 * caller is free at the limit, and past the cap a new ask fails at once (null).
 */
suspend fun outsideType(resolver: ContentResolver, uri: Uri, waitMillis: Long = OUTSIDE_TYPE_WAIT_MILLIS): String? =
    withTimeoutOrNull(waitMillis) { outsideCall { type(resolver, uri) }.getOrNull() }

/** At most this many calls whose work has not returned; past it a new call fails at once. */
const val MAX_OUTSIDE_CALLS_IN_FLIGHT = 16
private val outsidePlaces = CountedPlaces(MAX_OUTSIDE_CALLS_IN_FLIGHT)

/** Releases past a call's holders (0 unless this file is wrong). */
private val outsideOverReleases = java.util.concurrent.atomic.AtomicInteger()

/**
 * The threads' own limit, apart from the count: each call held has at most a worker and a closer at once. Were the
 * count ever wrong, the pool still refuses past this; refused work never runs, and its caller is told
 * [OutsideAppNotAnsweringException].
 */
internal const val MAX_OUTSIDE_THREADS = 2 * MAX_OUTSIDE_CALLS_IN_FLIGHT

private val outsidePool = limitedOwnThreads(MAX_OUTSIDE_THREADS, "futacha-outside")

/**
 * Workers and closers: each on a (cached) thread of its own, so one held by a stuck app holds nothing anyone else waits
 * on; their number is held down by the cap, and by [MAX_OUTSIDE_THREADS] apart from it.
 */
private val outsideThreads = CoroutineScope(SupervisorJob() + CoroutineName("outside-documents") + outsidePool.asCoroutineDispatcher())

/** For the tests: releases past the holders so far, and the threads alive now. */
internal fun outsideOverReleaseCount(): Int = outsideOverReleases.get()

internal fun outsideThreadsAlive(): Int = outsidePool.poolSize

/** Another app left too many calls unanswered: told at once rather than adding more. */
class OutsideAppNotAnsweringException :
    java.io.IOException("ほかのアプリが応答しない読み込みが多すぎます。しばらく待ってから試してください。")

/** Calls whose work (or closing) has not returned yet, the ones a stuck app holds included. */
fun outsideCallsInFlight(): Int = outsidePlaces.inUse()

private fun takeOutsideCall(): OutsideCall {
    val place = outsidePlaces.tryTake() ?: throw OutsideAppNotAnsweringException()
    return OutsideCall { val _ = place.giveBack() }
}

/**
 * Runs [work] on its own worker and waits for its answer, as [OutsideCall] describes. Every failure comes back as a
 * failed [Result] (the work's own, and [OutsideAppNotAnsweringException] when too many calls are held), so each caller
 * says what a failure means there: a refusal the picker did not expect crashed the app. Cancellation is rethrown.
 */
suspend fun <T> outsideCall(release: (T) -> Unit = {}, work: suspend OutsideCall.() -> T): Result<T> =
    runSuspendCatchingPreservingCancellation { outsideCallOrThrow(release, work) }

private suspend fun <T> outsideCallOrThrow(release: (T) -> Unit, work: suspend OutsideCall.() -> T): T {
    val call = takeOutsideCall()
    val answer = CompletableDeferred<T>()
    val worker = outsideThreads.launch {
        try {
            val value = call.work()
            if (!answer.complete(value)) release(value)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            // Handed to the caller as it is (its own cancellation included, which the caller no longer waits for).
            answer.completeExceptionally(failure)
        }
    }
    // Once, however the worker ends: also when it never started (cancelled before its thread took it, or refused by
    // the pool), where a finally in its body never runs and the place was never given back.
    val _ = worker.invokeOnCompletion {
        val _ = answer.completeExceptionally(OutsideAppNotAnsweringException())
        call.release()
    }
    try {
        return answer.await()
    } catch (cancelled: CancellationException) {
        // An answer that came just as the caller was cancelled is released, not lost.
        if (!answer.completeExceptionally(cancelled)) {
            val _ = runCatching { answer.getCompleted() }.onSuccess(release)
        }
        call.cancel()
        worker.cancel(cancelled)
        throw cancelled
    }
}
