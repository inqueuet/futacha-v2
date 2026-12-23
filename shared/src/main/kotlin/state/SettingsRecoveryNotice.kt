package com.valoser.futacha.shared.state

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A message shown once after a damaged settings file was replaced by what
 * could be recovered from it. The platform storage keeps the message on disk
 * until it is acknowledged, so a recovery that happened in a background
 * worker is still reported the next time the app is opened.
 */
object SettingsRecoveryNotices {
    /** The notice currently shown: [title] and [message], under a [number] of its own (a notice posted again gets a new one). */
    data class Notice(val title: String, val message: String, val number: Long = 0L)

    private class Pending(val key: String, val notice: Notice, val onAcknowledged: () -> Unit)

    private val numbers = java.util.concurrent.atomic.AtomicLong()

    /**
     * Where an acknowledgement runs: it deletes the notice's file, and the dialog's OK calls [acknowledge] on the main
     * thread. One at a time, in the order of the OKs; the tests run them in place.
     */
    @Volatile internal var acknowledgementDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val acknowledgements = CoroutineScope(SupervisorJob())

    // Notices from different sources (settings file, toshiaki saved data) are
    // queued instead of replacing each other; one source keeps one notice.
    private val pendingState = MutableStateFlow<List<Pending>>(emptyList())
    private val noticeState = MutableStateFlow<Notice?>(null)
    private val messageState = MutableStateFlow<String?>(null)

    val notice: StateFlow<Notice?> = noticeState.asStateFlow()
    val message: StateFlow<String?> = messageState.asStateFlow()

    internal fun post(
        message: String,
        title: String = SETTINGS_RECOVERY_NOTICE_TITLE,
        key: String = SETTINGS_RECOVERY_NOTICE_KEY,
        onAcknowledged: () -> Unit
    ) {
        val pending = Pending(key, Notice(title, message, numbers.incrementAndGet()), onAcknowledged)
        synchronized(this) {
            val current = pendingState.value
            val index = current.indexOfFirst { it.key == key }
            publish(if (index >= 0) current.toMutableList().also { it[index] = pending } else current + pending)
        }
    }

    /**
     * Acknowledges [shown], the notice the dialog showed, and only it; the next queued one (if any) follows. A notice
     * posted since (also one that replaced it under the same key) stays, and its own acknowledgement is not run: the
     * close used to drop whatever was first.
     */
    fun acknowledge(shown: Notice) {
        val acknowledged = synchronized(this) {
            val current = pendingState.value
            current.firstOrNull()?.takeIf { it.notice == shown }?.also { publish(current.drop(1)) }
        }
        // Run outside the lock and off the caller's thread (the main one): it writes the acknowledgement to disk. The
        // shown list changed already; a failure leaves the file, and the notice is shown again at the next start.
        acknowledged?.let { pending ->
            val _ = acknowledgements.launch(acknowledgementDispatcher) { val _ = runCatching(pending.onAcknowledged) }
        }
    }

    /**
     * The list, and what is shown of it, change together; called under the object's lock only (posts come from more
     * than one thread, and a read and a write apart let one undo the other).
     */
    private fun publish(pending: List<Pending>) {
        check(Thread.holdsLock(this))
        pendingState.value = pending
        noticeState.value = pending.firstOrNull()?.notice
        messageState.value = pending.firstOrNull()?.notice?.message
    }
}

internal const val SETTINGS_RECOVERY_NOTICE_TITLE = "設定を復元しました"
internal const val SETTINGS_RECOVERY_NOTICE_KEY = "settings"

internal fun buildSettingsRecoveryNoticeMessage(
    recoveredEntryCount: Int,
    appLockPasswordLost: Boolean,
    backupFileName: String?
): String = buildString {
    if (recoveredEntryCount > 0) {
        append("設定ファイルが破損していたため、読み取れた設定だけを復元しました。")
        append("板・NGなどの一部の設定が初期状態に戻っている可能性があります。")
    } else {
        append("設定ファイルが破損していて読み取れなかったため、設定を初期状態に戻しました。")
    }
    if (appLockPasswordLost) {
        append("\n\nアプリロックのパスワードを復元できませんでした。")
        append("本体の画面ロックで確認したあと、新しいパスワードを設定してください。")
        append("本体に画面ロックがない場合は、アプリロックは解除されます。")
    }
    if (backupFileName != null) {
        append("\n\n破損したファイルは設定の保存場所に「")
        append(backupFileName)
        append("」として残してあります。")
    }
}
