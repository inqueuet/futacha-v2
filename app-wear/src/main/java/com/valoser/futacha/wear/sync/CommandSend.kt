package com.valoser.futacha.wear.sync

import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WATCH_PHONE_CAPABILITY
import com.valoser.futacha.wear.WearLog
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The Data Layer calls a send makes; one place, so a test answers them late, never, or by throwing. */
internal interface CommandRoute {
    /** The phones with the v2 capability that are reachable now. */
    fun reachablePhones(): Task<CapabilityInfo>
    fun messagePhone(nodeId: String, path: String, payload: ByteArray): Task<Int>

    companion object {
        fun of(context: android.content.Context): CommandRoute = object : CommandRoute {
            private val appContext = context.applicationContext
            override fun reachablePhones(): Task<CapabilityInfo> =
                Wearable.getCapabilityClient(appContext).getCapability(WATCH_PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            override fun messagePhone(nodeId: String, path: String, payload: ByteArray): Task<Int> =
                Wearable.getMessageClient(appContext).sendMessage(nodeId, path, payload)
        }
    }
}

/** How long a send may take, from finding the phone to its answer; shorter than the wait for a delete's answer. */
internal const val WATCH_COMMAND_SEND_DEADLINE_MILLIS = 10_000L

/**
 * One send to the phone, finding it and sending to it under one deadline. Exactly one of onSent (a phone took the
 * message) and onNotSent follows, through [post]: [WatchCommandNotSent.NotConnected] when no phone was found, the lookup
 * failed, every send failed, or the deadline passed before any send was handed over; [WatchCommandNotSent.Unconfirmed]
 * when the deadline passed with a send handed over and not answered (it may still arrive). A lookup answering after
 * the deadline starts no send. Before, the lookup and each send had no end: a cancelled lookup, or one send never
 * answering while the others failed, gave no answer at all, and a send could start after the delete's wait had ended.
 */
internal class CommandSend(
    private val route: CommandRoute,
    /** Runs the deadline after the given time. */
    private val schedule: (Long, () -> Unit) -> Unit,
    /** Runs an answer (on the main thread in the app). */
    private val post: (() -> Unit) -> Unit,
    private val listeners: Executor,
    private val pickTargets: (List<Node>) -> List<Node> = { nodes -> pickWatchTargetNodes(nodes) { it.isNearby } },
) {
    /** Sends [payload] on [path]; see the class for the answers. */
    fun run(path: String, payload: ByteArray, onSent: () -> Unit, onNotSent: OnWatchCommandNotSent) {
        val ended = AtomicBoolean(false)
        val handedOver = AtomicBoolean(false)
        fun end(answer: () -> Unit) { if (ended.compareAndSet(false, true)) post(answer) }
        fun notSent(reason: WatchCommandNotSent) = end { onNotSent(reason) }
        schedule(WATCH_COMMAND_SEND_DEADLINE_MILLIS) {
            WearLog.w(TAG, "No answer in time for $path")
            notSent(if (handedOver.get()) WatchCommandNotSent.Unconfirmed else WatchCommandNotSent.NotConnected)
        }
        val lookup = runCatching { route.reachablePhones() }.getOrElse {
            WearLog.failure(TAG, "Resolving the phone for $path (dropped)", it)
            return notSent(WatchCommandNotSent.NotConnected)
        }
        lookup.addOnCompleteListener(listeners) { found ->
            if (ended.get()) return@addOnCompleteListener
            if (!found.isSuccessful) {
                WearLog.failure(TAG, "Resolving the phone for $path (dropped)", found.exception)
                return@addOnCompleteListener notSent(WatchCommandNotSent.NotConnected)
            }
            val targets = pickTargets(found.result?.nodes.orEmpty().toList())
            if (targets.isEmpty()) {
                WearLog.i(TAG, "No reachable v2 phone; dropped $path")
                return@addOnCompleteListener notSent(WatchCommandNotSent.NotConnected)
            }
            val remaining = AtomicInteger(targets.size)
            targets.forEach { node ->
                val sending = runCatching { route.messagePhone(node.id, path, payload) }.getOrElse {
                    WearLog.failure(TAG, "sendMessage for $path", it)
                    if (remaining.decrementAndGet() == 0) notSent(WatchCommandNotSent.NotConnected)
                    return@forEach
                }
                handedOver.set(true)
                sending.addOnCompleteListener(listeners) { task ->
                    if (task.isSuccessful) return@addOnCompleteListener end(onSent)
                    WearLog.failure(TAG, "sendMessage for $path", task.exception)
                    if (remaining.decrementAndGet() == 0) notSent(WatchCommandNotSent.NotConnected)
                }
            }
        }
    }

    private companion object {
        const val TAG = "PhoneCommandClient"
    }
}
