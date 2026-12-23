package com.valoser.futacha.wear.sync

import com.valoser.futacha.wear.WearLog
import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.valoser.futacha.shared.ai.FUTACHA_AI_WATCH_RELAY_PARAMETER
import com.valoser.futacha.shared.ai.FUTACHA_AI_WATCH_RELAY_WEAR_OS
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.buildFutachaAiDeepLink
import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandType
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.encodeWatchClockRequestPayload
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PhoneCommandClient(
    context: Context
) : WatchPhoneCommands {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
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
            // A unique stamp, kept with its send order: the answer to a later request wins over a late one to an earlier.
            payload = encodeWatchClockRequestPayload(WatchPhoneModeStore.requestSent()),
            onNotSent = onNotSent,
            onSent = {}
        )
    }

    override fun requestRefresh(onNotSent: OnWatchCommandNotSent) {
        sendCommand(WatchCommand(type = WatchCommandType.Refresh), onNotSent, onSent = {})
    }

    /**
     * Every request goes as a message to a phone that declares the v2 capability (Phase 9,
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

    override fun removeFromWatchList(kind: WatchListKind, key: String, foundAtMillis: Long, onNotSent: OnWatchCommandNotSent): String {
        val commandId = nextCommandId()
        sendCommand(
            WatchCommand(
                type = WatchCommandType.RemoveFromWatchList,
                commandId = commandId,
                listKind = kind,
                itemKey = key,
                itemFoundAtMillis = foundAtMillis,
            ),
            onNotSent,
            onSent = {},
        )
        return commandId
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
            onNotSent,
            onSent = {}
        )
    }

    /**
     * Sends [command]. Exactly one of [onSent] (a phone took the message) and [onNotSent] (why not) follows, on the main
     * thread. Handing the message over is not its arrival: what depends on the arrival goes in [onSent]. It returned
     * true once the message was handed over, and the phone app was brought up for a command that never arrived.
     */
    private fun sendCommand(command: WatchCommand, onNotSent: OnWatchCommandNotSent, onSent: () -> Unit) {
        val commandWithId = command.takeIf { !it.commandId.isNullOrBlank() }
            ?: command.copy(commandId = nextCommandId())
        val payload = encodeWatchCommandWithinLimit(json, commandWithId)
        if (payload == null) {
            WearLog.w(TAG, "Dropped watch command because payload is too large")
            mainHandler.post { onNotSent(WatchCommandNotSent.TooLarge) }
            return
        }
        sendMessage(path = WATCH_COMMAND_PATH, payload = payload, onNotSent = onNotSent, onSent = onSent)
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
        deepLink: String?,
        onNotSent: OnWatchCommandNotSent
    ) {
        // Only a command a phone took brings the phone app up (one that never arrived brought it up for nothing). A link
        // that could not be made whole is not made at all: the command itself still goes over the Data Layer.
        sendCommand(command, onNotSent, onSent = { deepLink?.let(::bringPhoneAppToFront) })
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
            WearLog.failure(TAG, "Requesting the remote activity", error)
            return
        }
        future.addListener(
            {
                completed.set(true)
                runCatching { future.get() }.onFailure { error ->
                    WearLog.failure(TAG, "The remote activity request", error)
                }
            },
            mainExecutor
        )
        mainHandler.postDelayed(
            {
                if (completed.compareAndSet(false, true)) {
                    WearLog.w(TAG, "Remote activity request timed out")
                    future.cancel(true)
                }
            },
            WATCH_REMOTE_ACTIVITY_TIMEOUT_MILLIS
        )
    }

    private val sends = CommandSend(
        route = CommandRoute.of(appContext),
        schedule = { delayMillis, block -> mainHandler.postDelayed(block, delayMillis) },
        post = { answer -> mainHandler.post(answer) },
        listeners = mainExecutor,
    )

    private fun sendMessage(path: String, payload: ByteArray, onNotSent: OnWatchCommandNotSent, onSent: () -> Unit) =
        sends.run(path, payload, onSent, onNotSent)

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

