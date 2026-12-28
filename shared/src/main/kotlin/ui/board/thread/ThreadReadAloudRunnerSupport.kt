package com.valoser.futacha.shared.ui.board.thread

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
internal data class ThreadReadAloudRunnerCallbacks(
    val onSegmentStart: (ReadAloudSegment, Int) -> Unit = { _, _ -> },
    val scrollToSegment: suspend (ReadAloudSegment) -> Unit = {},
    val speakSegment: suspend (ReadAloudSegment) -> Unit,
    /** The segments read after the one about to be spoken, as far as it is known that they may be; empty at the end. */
    val hintNextSegments: (List<ReadAloudSegment>) -> Unit = {},
    val onFailure: suspend (Throwable) -> Unit = {}
)

/** How many posts after the one spoken are told to the voice. */
internal const val READ_ALOUD_POSTS_AHEAD = 4

internal data class ThreadReadAloudRunResult(
    val completedNormally: Boolean,
    val nextIndex: Int
)

internal data class ThreadReadAloudFinalState(
    val status: ReadAloudStatus,
    val message: String? = null
)

internal fun buildThreadReadAloudRunnerCallbacks(
    onSegmentStart: (ReadAloudSegment, Int) -> Unit,
    scrollToPostIndex: suspend (Int) -> Unit,
    speakText: suspend (String) -> Unit,
    onFailure: suspend (Throwable) -> Unit,
    hintNextTexts: (List<String>) -> Unit = {}
): ThreadReadAloudRunnerCallbacks {
    return ThreadReadAloudRunnerCallbacks(
        onSegmentStart = onSegmentStart,
        scrollToSegment = { segment ->
            scrollToPostIndex(segment.postIndex)
        },
        speakSegment = { segment ->
            speakText(segment.body)
        },
        hintNextSegments = { next -> hintNextTexts(next.map { it.body }) },
        onFailure = onFailure
    )
}

internal fun resolveThreadReadAloudFinalState(
    completedNormally: Boolean,
    currentStatus: ReadAloudStatus
): ThreadReadAloudFinalState {
    return when {
        completedNormally -> ThreadReadAloudFinalState(
            status = ReadAloudStatus.Idle,
            message = buildReadAloudCompletedMessage()
        )
        currentStatus is ReadAloudStatus.Paused -> ThreadReadAloudFinalState(status = currentStatus)
        else -> ThreadReadAloudFinalState(status = ReadAloudStatus.Idle)
    }
}

internal suspend fun runThreadReadAloudSession(
    startIndex: Int,
    segments: List<ReadAloudSegment>,
    isRunnerActive: () -> Boolean,
    wasCancelledByUser: () -> Boolean,
    callbacks: ThreadReadAloudRunnerCallbacks,
    /**
     * The segment as it may be spoken now, or null when its post is no longer shown (hidden, deleted, gone). Asked before
     * the reading moves to a post and again right before its text is spoken: scrolling there takes time, and a post hidden
     * meanwhile was read. No default: every reading says what is shown.
     */
    segmentNow: suspend (ReadAloudSegment) -> ReadAloudSegment?,
    /**
     * The segments as they are now, read again after each one is spoken (re-audit L39: the list of the start was read to
     * the end, posts hidden by NG since were read, and posts that came in were not). Null keeps [segments].
     */
    latestSegments: (() -> List<ReadAloudSegment>)? = null
): ThreadReadAloudRunResult {
    var index = startIndex.coerceAtLeast(0)
    var segments = segments
    try {
        while (index < segments.size && isRunnerActive()) {
            val planned = segments[index]
            fun advance() {
                val refreshed = latestSegments?.invoke()
                if (refreshed == null || refreshed === segments) {
                    index += 1
                } else {
                    index = nextReadAloudIndexAfter(segments, index, refreshed)
                    segments = refreshed
                }
            }
            val segment = segmentNow(planned)
            if (segment == null) { advance(); continue }
            callbacks.onSegmentStart(segment, index)
            try {
                callbacks.scrollToSegment(segment)
            } catch (error: CancellationException) {
                // A touch on the list interrupts the scroll animation with a
                // CancellationException while this coroutine stays active;
                // keep reading instead of ending the session silently.
                currentCoroutineContext().ensureActive()
                if (error is TimeoutCancellationException) throw error
            }
            coroutineScope {
                // The next texts are told ahead only once they may be spoken themselves; an answer still awaited comes while
                // this one is spoken, and holds nothing up. Several: a few short posts are over before a long one is made.
                val next = segments.subList(index + 1, minOf(index + 1 + READ_ALOUD_POSTS_AHEAD, segments.size))
                val told = ArrayList<ReadAloudSegment>(next.size)
                val hint = launch(start = CoroutineStart.UNDISPATCHED) {
                    next.forEach { planned -> segmentNow(planned)?.let { told += it; callbacks.hintNextSegments(told.toList()) } }
                }
                // Nothing told yet: what was told for the segment before this one is over.
                if (told.isEmpty()) callbacks.hintNextSegments(emptyList())
                // Nothing comes between this and the speaking.
                segmentNow(planned)?.let { callbacks.speakSegment(it) }
                hint.cancel()
            }
            advance()
        }
        return if (index >= segments.size && isRunnerActive()) {
            ThreadReadAloudRunResult(
                completedNormally = true,
                nextIndex = 0
            )
        } else {
            ThreadReadAloudRunResult(
                completedNormally = false,
                nextIndex = index
            )
        }
    } catch (error: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        callbacks.onFailure(error)
        return ThreadReadAloudRunResult(
            completedNormally = false,
            nextIndex = index
        )
    } catch (error: CancellationException) {
        if (!wasCancelledByUser()) {
            throw error
        }
        currentCoroutineContext().ensureActive()
        return ThreadReadAloudRunResult(
            completedNormally = false,
            nextIndex = index
        )
    } catch (error: Exception) {
        callbacks.onFailure(error)
        return ThreadReadAloudRunResult(
            completedNormally = false,
            nextIndex = index
        )
    }
}

/**
 * Where reading goes on in [refreshed] after [old]`[spoken]` was read: right after it when it is still there; otherwise at
 * the first of the segments that were still to come; otherwise at the first new one; otherwise the end.
 */
internal fun nextReadAloudIndexAfter(old: List<ReadAloudSegment>, spoken: Int, refreshed: List<ReadAloudSegment>): Int {
    // Posts are matched by their id (L12): an updated text or a moved list position is still the same post.
    val spokenId = old[spoken].postId
    val same = refreshed.indexOfFirst { it.postId == spokenId }
    if (same >= 0) return same + 1
    val ahead = old.drop(spoken + 1).mapTo(HashSet()) { it.postId }
    refreshed.indexOfFirst { it.postId in ahead }.takeIf { it >= 0 }?.let { return it }
    val known = old.mapTo(HashSet()) { it.postId }
    refreshed.indexOfFirst { it.postId !in known }.takeIf { it >= 0 }?.let { return it }
    return refreshed.size
}
