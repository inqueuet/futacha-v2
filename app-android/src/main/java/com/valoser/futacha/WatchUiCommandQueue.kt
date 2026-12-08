package com.valoser.futacha

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hands watch commands to the app UI only while a MainActivity is started
 * (C4-1). The app's command collector stays composed in the background and
 * received a command at once, so a command for a phone whose activity start
 * was blocked opened the thread in the background and was forwarded to the
 * thread screen, which ran it (read-aloud) whenever the user opened the app,
 * hours later. Now a command waits here, in receive order, until an activity
 * has started, for at most [maxAgeMillis] since it was received; it then
 * enters the bridge with the rest of its age as the bridge's limit.
 *
 * With [startedActivities] null every command enters the bridge at once (old
 * behavior, used where the activity count is unknown).
 */
internal class WatchUiCommandQueue(
    private val scope: CoroutineScope,
    private val startedActivities: StateFlow<Int>?,
    private val enqueue: (command: FutachaAiCommand, maxAgeMillis: Long) -> Boolean,
    private val nowElapsedMillis: () -> Long,
    private val maxAgeMillis: Long = WATCH_UI_COMMAND_MAX_AGE_MILLIS,
    private val warn: (String) -> Unit = { message -> Logger.w(TAG, message) },
    /**
     * Called with the watches whose waiting commands were dropped, so only those are told (audit 11); null in the
     * set stands for a command whose sender is not known. Dropped: too old, pushed out of a full queue, or refused
     * by the AI command queue (the last two were only logged, and the watch went on showing "要求しました").
     */
    private val onExpired: (Set<String?>) -> Unit = {}
) {
    private val lock = Any()
    private class Waiting(val command: FutachaAiCommand, val receivedAt: Long, val sourceNodeId: String?)

    private val pending = ArrayDeque<Waiting>()
    private var flushJob: Job? = null

    /** False only when the bridge refused a command handed over at once. */
    fun submit(command: FutachaAiCommand, sourceNodeId: String? = null): Boolean {
        val started = startedActivities ?: return enqueue(command, maxAgeMillis)
        var pushedOut: Waiting? = null
        synchronized(lock) {
            // Behind a waiting command it waits too, so the order is kept.
            if (pending.isEmpty() && started.value > 0) return enqueue(command, maxAgeMillis)
            if (pending.size >= WATCH_UI_COMMAND_QUEUE_MAX) {
                val dropped = pending.removeFirst()
                warn("Dropped waiting watch command because the queue is full: ${dropped.command.action.id}")
                pushedOut = dropped
            }
            pending.addLast(Waiting(command, nowElapsedMillis(), sourceNodeId))
            if (flushJob?.isActive != true) {
                flushJob = scope.launch { flushWhenStarted(started) }
            }
        }
        pushedOut?.let { onExpired(setOf(it.sourceNodeId)) }
        return true
    }

    private suspend fun flushWhenStarted(started: StateFlow<Int>) {
        while (true) {
            val oldestAt = synchronized(lock) {
                pending.firstOrNull()?.receivedAt ?: run {
                    flushJob = null
                    return
                }
            }
            val waitMillis = maxAgeMillis - (nowElapsedMillis() - oldestAt)
            val isStarted = waitMillis > 0 &&
                withTimeoutOrNull(waitMillis) { started.first { it > 0 } } != null
            val expiredSources = linkedSetOf<String?>()
            var done = false
            synchronized(lock) {
                val now = nowElapsedMillis()
                while (pending.isNotEmpty() &&
                    !isWithinWatchUiCommandMaxAge(pending.first().receivedAt, now, maxAgeMillis)
                ) {
                    val expired = pending.removeFirst()
                    warn("Dropped watch command because no app screen started in time: ${expired.command.action.id}")
                    expiredSources += expired.sourceNodeId
                }
                if (isStarted) {
                    while (pending.isNotEmpty()) {
                        val waiting = pending.removeFirst()
                        val command = waiting.command
                        val remaining = (maxAgeMillis - (now - waiting.receivedAt)).coerceAtLeast(0L)
                        if (!enqueue(command, remaining)) {
                            warn("Dropped watch command because AI command queue is full: ${command.action.id}")
                            expiredSources += waiting.sourceNodeId
                        }
                    }
                }
                if (pending.isEmpty()) {
                    flushJob = null
                    done = true
                }
            }
            if (expiredSources.isNotEmpty()) onExpired(expiredSources)
            if (done) return
        }
    }

    private companion object {
        const val TAG = "WatchUiCommandQueue"
        const val WATCH_UI_COMMAND_QUEUE_MAX = 32
    }
}

/**
 * The watches (node ids) to tell that their command was dropped: the senders (audit 11: every reachable v2 watch was
 * told), plus every reachable one when a sender is not known. A known sender is told directly, without asking which
 * watches are reachable: that lookup can time out or lag behind a watch that just connected, and the sender was then
 * left out and never told (Phase 11 audit).
 */
internal suspend fun watchDroppedCommandTargetIds(senders: Set<String?>, reachableIds: suspend () -> List<String>): List<String> {
    val known = senders.filterNotNull()
    return if (null in senders) (known + reachableIds()).distinct() else known
}
