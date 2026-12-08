package com.valoser.futacha.wear.sync

import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.ai.FUTACHA_AI_WATCH_RELAY_PARAMETER
import com.valoser.futacha.shared.ai.FUTACHA_AI_WATCH_RELAY_WEAR_OS
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.buildFutachaAiDeepLink
import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_PHONE_CAPABILITY
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandType
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.encodeWatchClockRequestPayload
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PhoneCommandClient(
    private val context: Context
) : WatchPhoneCommands {
    private val json = Json { ignoreUnknownKeys = true }
    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val remoteActivityHelper = RemoteActivityHelper(appContext, mainExecutor)
    private val commandSequence = AtomicInteger(0)

    override fun requestSnapshot(onNotSent: OnWatchCommandNotSent) {
        sendMessage(
            path = WATCH_REQUEST_SNAPSHOT_PATH,
            // The watch clock: the phone answers with its own so the watch can learn the offset
            // (an older phone build ignores the payload).
            payload = encodeWatchClockRequestPayload(System.currentTimeMillis()),
            onNotSent = onNotSent
        )
    }

    override fun requestRefresh(onNotSent: OnWatchCommandNotSent) {
        sendCommand(WatchCommand(type = WatchCommandType.Refresh), onNotSent)
    }

    /**
     * Every request goes as a message to a phone that declares [WATCH_PHONE_CAPABILITY] (Phase 9,
     * 9-1). [onNotSent] runs (on the main thread) when there is none, the send fails or the command is too large: nothing
     * is queued, since a command the Data Layer delivered on reconnection could start reading
     * hours later.
     */
    override fun openBoardOnPhone(
        boardId: String,
        boardUrl: String,
        onNotSent: OnWatchCommandNotSent
    ) {
        val commandId = nextCommandId()
        val command = WatchCommand(
            type = WatchCommandType.SelectBoard,
            boardId = boardId,
            boardUrl = boardUrl,
            commandId = commandId
        )
        sendOpenCommandAndBringPhoneAppToFront(
            command = command,
            deepLink = buildFutachaAiDeepLink(
                action = FutachaAiAction.OpenBoard,
                parameters = mapOf(
                    "boardId" to boardId,
                    "boardUrl" to boardUrl,
                    "commandId" to commandId,
                    FUTACHA_AI_WATCH_RELAY_PARAMETER to FUTACHA_AI_WATCH_RELAY_WEAR_OS
                )
            ),
            onNotSent = onNotSent
        )
    }

    override fun openThreadOnPhone(
        boardId: String,
        boardUrl: String,
        threadId: String,
        onNotSent: OnWatchCommandNotSent
    ) {
        val commandId = nextCommandId()
        val command = WatchCommand(
            type = WatchCommandType.OpenThreadOnPhone,
            boardId = boardId,
            boardUrl = boardUrl,
            threadId = threadId,
            commandId = commandId
        )
        sendOpenCommandAndBringPhoneAppToFront(
            command = command,
            deepLink = buildFutachaAiDeepLink(
                action = FutachaAiAction.OpenThread,
                parameters = mapOf(
                    "boardId" to boardId,
                    "boardUrl" to boardUrl,
                    "threadId" to threadId,
                    "commandId" to commandId,
                    FUTACHA_AI_WATCH_RELAY_PARAMETER to FUTACHA_AI_WATCH_RELAY_WEAR_OS
                )
            ),
            onNotSent = onNotSent
        )
    }

    override fun startReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) {
        sendThreadCommand(WatchCommandType.StartReadAloudOnPhone, thread, onNotSent)
    }

    override fun pauseReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) {
        sendThreadCommand(WatchCommandType.PauseReadAloudOnPhone, thread, onNotSent)
    }

    override fun stopReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) {
        sendThreadCommand(WatchCommandType.StopReadAloudOnPhone, thread, onNotSent)
    }

    override fun nextReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) {
        sendThreadCommand(WatchCommandType.NextReadAloudOnPhone, thread, onNotSent)
    }

    override fun previousReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent) {
        sendThreadCommand(WatchCommandType.PreviousReadAloudOnPhone, thread, onNotSent)
    }

    private fun sendThreadCommand(
        type: WatchCommandType,
        thread: WatchThreadSummary,
        onNotSent: OnWatchCommandNotSent
    ) {
        sendCommand(
            WatchCommand(
                type = type,
                boardId = thread.boardId,
                boardUrl = thread.boardUrl,
                threadId = thread.threadId
            ),
            onNotSent
        )
    }

    /** False when the command was not handed to the Data Layer; [onNotSent] then says why. */
    private fun sendCommand(command: WatchCommand, onNotSent: OnWatchCommandNotSent): Boolean {
        val commandWithId = command.takeIf { !it.commandId.isNullOrBlank() }
            ?: command.copy(commandId = nextCommandId())
        val payload = encodeWatchCommandWithinLimit(json, commandWithId)
        if (payload == null) {
            Log.w(TAG, "Dropped watch command because payload is too large")
            mainHandler.post { onNotSent(WatchCommandNotSent.TooLarge) }
            return false
        }
        sendMessage(path = WATCH_COMMAND_PATH, payload = payload, onNotSent = onNotSent)
        return true
    }

    /**
     * C4-3: the command itself always goes over the Data Layer, which only this
     * watch app can send and the phone runs as a watch command (allowed while
     * "AIアプリ操作" is OFF). The `futacha://ai` link (same commandId, marked as
     * a watch relay) only brings the phone app to the front so the command is
     * picked up; any web page can open such a link, so the phone does not let
     * the link itself bypass the setting. When the link is allowed, both
     * arrive and the phone runs the commandId once.
     */
    private fun sendOpenCommandAndBringPhoneAppToFront(
        command: WatchCommand,
        deepLink: String,
        onNotSent: OnWatchCommandNotSent
    ) {
        // A command that could not be sent does not bring the phone app up for nothing (audit 07).
        if (sendCommand(command, onNotSent)) bringPhoneAppToFront(deepLink)
    }

    /** Best effort: the command itself was already sent over the Data Layer. */
    private fun bringPhoneAppToFront(deepLink: String) {
        val completed = AtomicBoolean(false)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            data = deepLink.toUri()
        }
        val future = runCatching {
            remoteActivityHelper.startRemoteActivity(intent, null)
        }.getOrElse { error ->
            Log.w(TAG, "Failed to request remote activity (${error.javaClass.simpleName})")
            return
        }
        future.addListener(
            {
                completed.set(true)
                runCatching { future.get() }.onFailure { error ->
                    Log.w(TAG, "Remote activity request failed (${error.javaClass.simpleName})")
                }
            },
            mainExecutor
        )
        mainHandler.postDelayed(
            {
                if (completed.compareAndSet(false, true)) {
                    Log.w(TAG, "Remote activity request timed out")
                    future.cancel(true)
                }
            },
            WATCH_REMOTE_ACTIVITY_TIMEOUT_MILLIS
        )
    }

    private fun sendMessage(path: String, payload: ByteArray, onNotSent: OnWatchCommandNotSent) {
        val reportNotConnected = AtomicBoolean(false)
        val notConnectedOnce = {
            if (reportNotConnected.compareAndSet(false, true)) {
                mainHandler.post { onNotSent(WatchCommandNotSent.NotConnected) }
            }
        }
        Wearable.getCapabilityClient(appContext)
            .getCapability(WATCH_PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { info ->
                val targetNodes = pickWatchTargetNodes(info.nodes.toList()) { it.isNearby }
                if (targetNodes.isEmpty()) {
                    Log.i(TAG, "No reachable v2 phone; dropped $path")
                    notConnectedOnce()
                    return@addOnSuccessListener
                }
                val remaining = AtomicInteger(targetNodes.size)
                val delivered = AtomicBoolean(false)
                targetNodes.forEach { node ->
                    Wearable.getMessageClient(appContext)
                        .sendMessage(node.id, path, payload)
                        .addOnCompleteListener { task ->
                            if (task.isSuccessful) {
                                delivered.set(true)
                            } else {
                                Log.w(TAG, "sendMessage failed for $path to ${node.displayName}", task.exception)
                            }
                            if (remaining.decrementAndGet() == 0 && !delivered.get()) {
                                notConnectedOnce()
                            }
                        }
                }
            }
            .addOnFailureListener {
                Log.w(TAG, "Failed to resolve the phone for $path; dropped", it)
                notConnectedOnce()
            }
    }

    private fun nextCommandId(): String {
        val sequence = commandSequence.updateAndGet { current ->
            if (current == Int.MAX_VALUE) 1 else current + 1
        }
        return "wear-${System.currentTimeMillis()}-$sequence"
    }

    private companion object {
        private const val TAG = "PhoneCommandClient"
        private const val WATCH_REMOTE_ACTIVITY_TIMEOUT_MILLIS = 10_000L
    }
}

internal const val WATCH_COMMAND_PAYLOAD_MAX_BYTES = 4 * 1024

/** The command as sent, marked with this build's protocol version; null when it is over the size limit. */
internal fun encodeWatchCommandWithinLimit(json: Json, command: WatchCommand): ByteArray? {
    // Lets the phone tell this build from an older one without the capability lookup.
    val versioned = command.copy(protocolVersion = WATCH_PROTOCOL_VERSION)
    val payload = json.encodeToString(WatchCommand.serializer(), versioned).encodeToByteArray()
    return payload.takeIf { it.size <= WATCH_COMMAND_PAYLOAD_MAX_BYTES }
}

/** Nearby nodes first; any connected node when none is nearby. */
internal fun <T> pickWatchTargetNodes(nodes: List<T>, isNearby: (T) -> Boolean): List<T> =
    nodes.filter(isNearby).ifEmpty { nodes }

