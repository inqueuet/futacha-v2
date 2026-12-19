package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.awaitShown
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.util.startOfTextWithLostRest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.loadCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock

/*
 * ふたちゃの「下書きを端末に保存」（機能そろえ バッチ4、承認済み：設定のスイッチ・既定OFF）。
 *
 * 返信・スレ立てのフォームは、これまで画面の状態（remember／rememberSaveable）だけに置かれていて、スレッドや
 * カタログを離れると消えた。スイッチがONの時だけ、としあき(仮)と同じ共有ストアの下書き（返信は compatTabKey、
 * スレ立ては compatBoardKey）と、非公開ファイルの添付（persistCompatPostAttachment）へ書く。
 *
 * - 書くのは、そのキーのタブ（返信）・板（スレ立て）が共有ストアにある時だけ。Androidの下書きの表はタブ・板への
 *   外部キーを持ち、無いと書けない。無い間（タブを作る前、静的表示、公式でない板）は従来どおり画面の中だけ。
 * - 「空」は、題名・本文・添付がどれも無いこと。自動で入る削除キーや、送信後に残る名前・メールだけなら空とみなし、
 *   開いただけで書かない。空になったら（送信成功・クリア）記録と添付ファイルを消す。
 * - 削除キーは下書きに書かない（データ契約 §4.3 の安全面）。としあき(仮)が書いた削除キーはそのまま残す。
 * - 読み込みに失敗したら、その画面の間は消さない（空で上書きしない）。
 * - 書き込みは1つの列で順に行う。デバウンスは1.5秒（iOSの共有ストアは状態全体を書くため）で、フォームを閉じた時と
 *   画面を離れた時はすぐ書く。
 * - 同じスレッド・板の下書きは、としあき(仮)の書き込み画面にも出る（同じ記録のため）。
 */

private const val FUTACHA_DRAFT_TAG = "FutachaDraft"
internal const val FUTACHA_DRAFT_DEBOUNCE_MILLIS = 1_500L
internal const val FUTACHA_DRAFT_LOAD_FAILED_NOTICE = "下書きを読み込めませんでした"
internal const val FUTACHA_DRAFT_ATTACHMENT_REPLACED_NOTICE = "保存していた添付は、新しく選んだ添付に置き換えました"
internal const val FUTACHA_DRAFT_ATTACHMENT_LOST_NOTICE = "下書きの添付ファイルを読み込めなかったため、添付が外れました"

/** The fields of a reply or a new-thread form that the draft keeps (the delete key is not kept). */
internal data class FutachaDraftFields(
    val name: String = "",
    val email: String = "",
    val subject: String = "",
    val comment: String = "",
    val image: ImageData? = null
)

/** Only a subject, a comment or an attachment makes a draft; a name, a mail or an autofilled delete key alone does not. */
internal fun FutachaDraftFields.hasDraftContent(): Boolean =
    subject.isNotBlank() || comment.isNotBlank() || image != null

/**
 * What the form held when its stored draft was read. The two cases are told apart, never guessed from the texts: a text
 * edited in the middle starts neither with the stored one nor the other way round, in both cases.
 */
internal sealed interface FutachaFormAtRead {
    val fields: FutachaDraftFields

    /**
     * The form came back from the saved state of a screen that had already been compared with the stored draft (the
     * process was killed, or the screen made again): it holds that draft and every edit made since, so it is the newer.
     */
    data class Restored(override val fields: FutachaDraftFields, val heldPicture: Boolean = fields.image != null) : FutachaFormAtRead

    /** Typed into a new form while the stored draft was being read: both are kept. */
    data class TypedWhileReading(override val fields: FutachaDraftFields) : FutachaFormAtRead
}

/**
 * The text of a form field restored after the process was killed, unless it says its rest was lost
 * ([startOfTextWithLostRest]) and the stored text holds that start: then the stored one is the whole text.
 */
private fun wholeOf(formText: String, storedText: String): String =
    if (startOfTextWithLostRest(formText)?.let(storedText::startsWith) == true) storedText else formText

/** The stored draft merged with the form as it was when the draft was read ([FutachaFormAtRead]). */
internal fun mergeFutachaDraftFields(stored: FutachaDraftFields, form: FutachaFormAtRead): FutachaDraftFields = when (form) {
    is FutachaFormAtRead.Restored -> FutachaDraftFields(
        // Each text as the form has it (an emptied field stays empty), whole where the form's lost its rest.
        name = wholeOf(form.fields.name, stored.name),
        email = wholeOf(form.fields.email, stored.email),
        subject = wholeOf(form.fields.subject, stored.subject),
        comment = wholeOf(form.fields.comment, stored.comment),
        // A picture does not come back from the saved state: the stored one is the form's when the form last held one,
        // and a picture the person removed (not written yet when the app ended) stays removed. Before, it came back.
        image = form.fields.image ?: stored.image.takeIf { form.heldPicture }
    )
    is FutachaFormAtRead.TypedWhileReading -> mergeTypedWhileReading(stored, form.fields)
}

/** The stored draft with what was typed before it was read: the typed text after the stored one, empty fields filled. */
private fun mergeTypedWhileReading(stored: FutachaDraftFields, typed: FutachaDraftFields): FutachaDraftFields {
    // Typed text that already starts with the stored one is taken as is (re-audit L31: a form restored after the process ended holds the
    // stored text plus what was typed, and joining them doubled it, "abc" and "abcd" -> "abc\nabcd").
    // A form restored after the process ended whose text could not be given back whole says so at its end
    // (savedTextLostNote): when the stored draft holds that start and more, the stored one is the whole text, and joining
    // them doubled it.
    fun join(a: String, b: String) = when {
        a.isBlank() -> b
        b.isBlank() || b == a -> a
        b.startsWith(a) -> b
        startOfTextWithLostRest(b)?.let(a::startsWith) == true -> a
        else -> a.trimEnd('\n') + "\n" + b
    }
    return FutachaDraftFields(
        name = typed.name.ifEmpty { stored.name },
        email = typed.email.ifEmpty { stored.email },
        subject = wholeOf(typed.subject, stored.subject).ifBlank { stored.subject },
        comment = join(stored.comment, typed.comment),
        image = typed.image ?: stored.image
    )
}

/** Where a draft is kept: a thread tab's reply draft, or a board's new-thread draft. */
internal sealed interface FutachaDraftOwner {
    val key: String
    data class Reply(override val key: String) : FutachaDraftOwner
    data class Build(override val key: String) : FutachaDraftOwner
}

/**
 * What one screen knows about its stored draft: the attachment file the record points at, and the picture it holds
 * (null = not known, e.g. a file としあき(仮) wrote that could not be read). Written only by the tasks of [FutachaDraftWriter].
 */
internal class FutachaDraftSession {
    var locator: String? = null
    var image: ImageData? = null
    /** The delete key another mode wrote into the record; kept as it was. */
    var storedDeleteKey: String = ""
    /**
     * Whether the stored draft has been read (or found to be none). Until then nothing is written: a form whose read
     * failed wrote its text over the stored draft (keeping only its delete key), and the stored text and picture were lost.
     */
    var storedDraftRead: Boolean = false
    /** Main thread only: whether the form has been compared with the record. */
    var loaded: Boolean = false
    /** What was last handed to the writer; cleared by the writer when that could not be written for want of a tab / board. */
    @kotlin.concurrent.Volatile
    var lastEnqueued: FutachaDraftFields? = null
    /** Main thread only: whether the mark of a send in flight was last asked to be there ([futachaSendInFlightKey]). */
    var sendMarked: Boolean = false
}

internal data class FutachaDraftRestore(val fields: FutachaDraftFields, val attachmentLost: Boolean)

/** [NoOwner]: the tab / board is not in the store yet, so the form stays in memory only (and is tried again later). */
internal enum class FutachaDraftWrite { Saved, Deleted, Skipped, NoOwner }

private data class StoredFutachaDraft(
    val name: String, val email: String, val subject: String, val comment: String,
    val attachmentUri: String?, val attachmentIsHandwriting: Boolean, val deleteKey: String
)

private suspend fun readStoredDraft(store: ClassicStore, owner: FutachaDraftOwner): StoredFutachaDraft? = when (owner) {
    is FutachaDraftOwner.Reply -> store.loadDraft(owner.key)?.let {
        StoredFutachaDraft(it.name, it.email, it.subject, it.comment, it.attachmentUri, it.attachmentIsHandwriting, it.deleteKey)
    }
    is FutachaDraftOwner.Build -> store.loadBuildDraft(owner.key)?.let {
        StoredFutachaDraft(it.name, it.email, it.subject, it.comment, it.attachmentUri, it.attachmentIsHandwriting, it.deleteKey)
    }
}

/** Reads the stored draft (and its attachment) into [session]; null when nothing worth restoring is stored. */
internal suspend fun loadFutachaDraft(
    store: ClassicStore,
    fileSystem: FileSystem?,
    owner: FutachaDraftOwner,
    session: FutachaDraftSession
): FutachaDraftRestore? {
    val stored = readStoredDraft(store, owner)
    session.storedDraftRead = true
    if (stored == null) return null
    session.locator = stored.attachmentUri
    session.storedDeleteKey = stored.deleteKey
    val image = stored.attachmentUri?.let { locator ->
        fileSystem?.let { fs -> loadCompatPostAttachment(fs, locator).getOrNull()?.copy(isHandwriting = stored.attachmentIsHandwriting) }
    }
    session.image = image
    val fields = FutachaDraftFields(stored.name, stored.email, stored.subject, stored.comment, image)
    val lost = stored.attachmentUri != null && image == null
    return if (fields.hasDraftContent() || lost) FutachaDraftRestore(fields, lost) else null
}

private suspend fun ownerExists(store: ClassicStore, owner: FutachaDraftOwner): Boolean = when (owner) {
    is FutachaDraftOwner.Reply -> store.tabs.first().any { it.key == owner.key }
    is FutachaDraftOwner.Build -> store.boards.first().any { it.key == owner.key }
}

private suspend fun deleteAttachmentFile(fileSystem: FileSystem?, locator: String?) {
    if (fileSystem == null || locator == null) return
    deleteCompatPostAttachment(fileSystem, locator, deleteContainer = true).onFailure {
        Logger.e(FUTACHA_DRAFT_TAG, "Failed to delete a draft attachment", it)
    }
}

/**
 * Writes [fields] as the draft of [owner]: nothing when the tab / board is not in the store (the form stays in memory
 * only), the record and its file are deleted when the fields are empty, else the record is saved with the attachment
 * written once per picture. The old file goes after the record no longer points at it.
 */
internal suspend fun persistFutachaDraft(
    store: ClassicStore,
    fileSystem: FileSystem?,
    owner: FutachaDraftOwner,
    fields: FutachaDraftFields,
    session: FutachaDraftSession,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds()
): FutachaDraftWrite {
    if (!ownerExists(store, owner)) return FutachaDraftWrite.NoOwner
    if (!session.storedDraftRead) return FutachaDraftWrite.Skipped
    if (!fields.hasDraftContent()) {
        when (owner) {
            is FutachaDraftOwner.Reply -> store.deleteDraft(owner.key)
            is FutachaDraftOwner.Build -> store.deleteBuildDraft(owner.key)
        }
        val old = session.locator
        session.locator = null
        session.image = null
        deleteAttachmentFile(fileSystem, old)
        return FutachaDraftWrite.Deleted
    }
    // The delete key as stored now (としあき(仮) writes it): a screen whose read failed knew none and wrote it back empty
    // (audit L31). Unreadable now too: nothing is written, so it is not lost.
    val deleteKey = try {
        readStoredDraft(store, owner)?.deleteKey ?: session.storedDeleteKey
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        session.storedDeleteKey
    }
    session.storedDeleteKey = deleteKey
    val image = fields.image
    var written: String? = null
    val locator = when {
        image == null -> null
        image === session.image && session.locator != null -> session.locator
        fileSystem != null -> persistCompatPostAttachment(fileSystem, owner.key, image).getOrThrow().also { written = it }
        else -> null
    }
    try {
        when (owner) {
            is FutachaDraftOwner.Reply -> store.saveDraft(
                ClassicReplyDraft(
                    tabKey = owner.key, name = fields.name, email = fields.email, subject = fields.subject,
                    comment = fields.comment, attachmentUri = locator,
                    attachmentIsHandwriting = locator != null && image?.isHandwriting == true,
                    deleteKey = deleteKey, updatedAtEpochMillis = nowEpochMillis
                )
            )
            is FutachaDraftOwner.Build -> store.saveBuildDraft(
                ClassicBuildDraft(
                    boardKey = owner.key, name = fields.name, email = fields.email, subject = fields.subject,
                    comment = fields.comment, attachmentUri = locator,
                    attachmentIsHandwriting = locator != null && image?.isHandwriting == true,
                    deleteKey = deleteKey, updatedAtEpochMillis = nowEpochMillis
                )
            )
        }
    } catch (failure: Throwable) {
        deleteAttachmentFile(fileSystem, written)
        throw failure
    }
    val old = session.locator
    session.locator = locator
    session.image = if (locator != null) image else null
    if (old != null && old != locator) deleteAttachmentFile(fileSystem, old)
    return FutachaDraftWrite.Saved
}

/**
 * One queue for every draft read and write, so a write handed over when a screen closes finishes before the screen
 * opened next reads the same record, and two writes of one draft never cross. The queue outlives the screens.
 */
/**
 * One enqueued draft write. When it was not kept (no tab / board yet, or a failure), the session forgets it was handed
 * over, so the next edit or leaving the screen writes the same text again: after a failure the close used to see the
 * same fields and skip the retry (audit 2026-12-08 G10).
 */
@Suppress("TooGenericExceptionCaught") // any write failure is told; a cancellation is rethrown
internal suspend fun writeEnqueuedFutachaDraft(
    session: FutachaDraftSession,
    fields: FutachaDraftFields,
    write: suspend () -> FutachaDraftWrite,
    onFailure: (Throwable) -> Unit,
) {
    try {
        // Typed before the screen made the tab: the next edit or leaving the screen tries again.
        if (write() == FutachaDraftWrite.NoOwner && session.lastEnqueued == fields) session.lastEnqueued = null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        if (session.lastEnqueued == fields) session.lastEnqueued = null
        onFailure(failure)
    }
}

/**
 * [typed] left in a form whose stored draft had not been read yet (the screen closed during the read): the stored draft
 * is read again and [typed] merged with it as when the read finishes on screen, then written. A read that fails writes
 * nothing, so the stored draft is not overwritten (audit 2026-12-08 G09).
 */
@Suppress("TooGenericExceptionCaught") // any read or write failure is told; a cancellation is rethrown
internal suspend fun writeFutachaDraftTypedWhileLoading(
    store: ClassicStore,
    fileSystem: FileSystem?,
    owner: FutachaDraftOwner,
    session: FutachaDraftSession,
    typed: FutachaFormAtRead,
    onFailure: (Throwable) -> Unit,
) {
    try {
        val restored = loadFutachaDraft(store, fileSystem, owner, session)
        val fields = restored?.let { mergeFutachaDraftFields(it.fields, typed) } ?: typed.fields
        val _ = persistFutachaDraft(store, fileSystem, owner, fields, session)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        onFailure(failure)
    }
}

internal object FutachaDraftWriter {
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    private val tasks = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (task in tasks) {
                try {
                    task()
                } catch (cancelled: CancellationException) {
                    Logger.e(FUTACHA_DRAFT_TAG, "A draft task was cancelled", cancelled)
                } catch (failure: Throwable) {
                    Logger.e(FUTACHA_DRAFT_TAG, "A draft task failed", failure)
                }
            }
        }
    }

    fun enqueue(task: suspend () -> Unit) {
        tasks.trySend(task)
    }

    suspend fun <T> run(block: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        enqueue {
            try {
                result.complete(block())
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
        return result.await()
    }
}

/**
 * What one send took from its form: every field and its picture, fixed when the send began. The draft store keeps it
 * apart from what is written in the form after that (a later edit of the same form, while it is in flight).
 */
internal class FutachaSendAttempt(private val sent: FutachaDraftFields) {
    /**
     * Whether [fields] still shows only what this send took (nothing edited since). The stored draft is kept while the
     * send is in flight (it may not go through) and marked as being sent ([futachaSendInFlightKey]). The picture is
     * compared by what it is, not by object ([samePostPicture]).
     */
    fun isStillShownBy(fields: FutachaDraftFields): Boolean =
        fields.name == sent.name && fields.email == sent.email && fields.subject == sent.subject &&
            fields.comment == sent.comment && samePostPicture(fields.image, sent.image)
}

/** How the persistence reads and fills one form. */
internal class FutachaDraftFormBinding(
    val read: () -> FutachaDraftFields,
    val isOpen: () -> Boolean,
    /** Fills the form with a restored draft (the delete key is left as it is). */
    val restore: (FutachaDraftFields) -> Unit,
    /**
     * The send of this form's text in flight, or null (audit M19). No default: every form says where its sends are, a
     * form that forgot it kept the sent text as a draft. While a send is in flight the stored draft is removed and what it
     * took is not written, so leaving the screen or the app ending mid-send does not bring the sent text back on the next
     * opening (inviting a second post); what is written in the form after the send began is a draft of its own and is
     * kept. If the send fails the form's text is written again when it ends.
     */
    val sending: () -> FutachaSendAttempt?,
)

/** The draft fields of a reply form: the picture kept is the restored one until the form took it. */
internal fun ThreadReplyDraft.toDraftFields(): FutachaDraftFields =
    // SanitizedAttachment step 5 (design 3, 4-2): the picture kept is the restored one until the form took it.
    FutachaDraftFields(name, email, subject, comment, pendingInput ?: imageData?.image)

/** The reply form of the thread screen. A restored draft keeps a name / mail already in the form. */
internal fun futachaReplyDraftFormBinding(
    binding: ThreadReplyDialogStateBinding,
    sending: () -> FutachaSendAttempt?,
): FutachaDraftFormBinding =
    FutachaDraftFormBinding(
        sending = sending,
        read = { binding.currentState().draft.toDraftFields() },
        isOpen = { binding.currentState().isVisible },
        restore = { stored ->
            val state = binding.currentState()
            // Design 4-2 (d): the picture the form already processed stays as it is; any other one waits as the input.
            val keepsProcessed = stored.image === state.draft.imageData?.image
            binding.setState(
                state.copy(
                    draft = state.draft.copy(
                        name = state.draft.name.ifEmpty { stored.name },
                        email = state.draft.email.ifEmpty { stored.email },
                        subject = stored.subject,
                        comment = stored.comment,
                        imageData = if (keepsProcessed) state.draft.imageData else null,
                        pendingInput = if (keepsProcessed) null else stored.image
                    )
                )
            )
        }
    )

/** The new-thread form of the catalog (its draft and its picture are kept apart by the screen). */
internal fun futachaCreateThreadDraftFormBinding(
    currentDraft: () -> CreateThreadDraft,
    currentImage: () -> com.valoser.futacha.shared.util.SanitizedAttachment?,
    currentPendingImage: () -> ImageData?,
    setDraft: (CreateThreadDraft) -> Unit,
    setImage: (com.valoser.futacha.shared.util.SanitizedAttachment?) -> Unit,
    setPendingImage: (ImageData?) -> Unit,
    isOpen: () -> Boolean,
    sending: () -> FutachaSendAttempt?,
): FutachaDraftFormBinding = FutachaDraftFormBinding(
    sending = sending,
    read = {
        val draft = currentDraft()
        FutachaDraftFields(draft.name, draft.email, draft.title, draft.comment, currentPendingImage() ?: currentImage()?.image)
    },
    isOpen = isOpen,
    restore = { stored ->
        val draft = currentDraft()
        setDraft(
            draft.copy(
                name = draft.name.ifEmpty { stored.name },
                email = draft.email.ifEmpty { stored.email },
                title = stored.subject,
                comment = stored.comment
            )
        )
        // Design 4-2 (d), as the reply form.
        if (stored.image !== currentImage()?.image) {
            setImage(null)
            setPendingImage(stored.image)
        } else {
            setPendingImage(null)
        }
    }
)

/**
 * Keeps one form's draft in the shared store while [enabled]: restores it when the screen opens (only into an empty
 * form), writes it 1.5 s after the last edit, at once when the form closes, and when the screen leaves.
 */
@Composable
internal fun FutachaDraftPersistenceEffect(
    store: ClassicStore,
    fileSystem: FileSystem?,
    owner: FutachaDraftOwner,
    enabled: Boolean,
    form: FutachaDraftFormBinding,
    onMessage: (String) -> Unit
) {
    // The form is read through the binding made with this owner: when the owner changes (another board's catalog), the
    // binding of the new composition reads the new board's form, which must not be written as the old board's draft.
    val formOfOwner = remember(owner, store) { form }
    val latestEnabled by rememberUpdatedState(enabled)
    val latestMessage by rememberUpdatedState(onMessage)
    val session = remember(owner, store) { FutachaDraftSession() }
    val screenShown = com.valoser.futacha.shared.ui.rememberScreenShown()
    // Whether this form has been compared with the stored draft. Saved with the form, so a form that comes back from the
    // saved state (a kill, the screen made again) is known to hold that draft and the edits since.
    var compared by rememberSaveable(owner.key, owner is FutachaDraftOwner.Reply) { mutableStateOf(false) }
    // Whether the form held a picture when last seen. Saved with the form (the picture itself is not), so a picture the
    // person removed before the app ended is told from one the saved state could not carry.
    var heldPicture by rememberSaveable(owner.key, owner is FutachaDraftOwner.Reply) { mutableStateOf(false) }
    fun formAtRead(fields: FutachaDraftFields): FutachaFormAtRead =
        if (compared) FutachaFormAtRead.Restored(fields, heldPicture = fields.image != null || heldPicture)
        else FutachaFormAtRead.TypedWhileReading(fields)
    /** The mark of a send in flight, in the same queue as the draft's writes and after them. A failure is only logged. */
    fun enqueueSendMark(inFlight: Boolean) {
        if (session.sendMarked == inFlight) return
        session.sendMarked = inFlight
        FutachaDraftWriter.enqueue {
            try {
                store.saveSharedData(mapOf(futachaSendInFlightKey(owner) to if (inFlight) FUTACHA_SEND_IN_FLIGHT else null))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Logger.e(FUTACHA_DRAFT_TAG, "Failed to keep the mark of a send", failure)
            }
        }
    }
    fun enqueueWrite(fields: FutachaDraftFields) {
        if (!session.loaded || fields == session.lastEnqueued) return
        session.lastEnqueued = fields
        FutachaDraftWriter.enqueue {
            writeEnqueuedFutachaDraft(session, fields, write = { persistFutachaDraft(store, fileSystem, owner, fields, session) }) { failure ->
                Logger.e(FUTACHA_DRAFT_TAG, "Failed to keep the draft", failure)
                latestMessage("下書きを保存できませんでした")
            }
        }
    }
    LaunchedEffect(owner, store, enabled) {
        session.loaded = false
        if (!enabled) return@LaunchedEffect
        // Read in the same turn of the queue as the draft (no later hop delays the form's start): whether a send of this
        // form was in flight when the app ended (or the screen went), so it may have gone through.
        var markedSending = false
        // A read that fails is tried again, ever more slowly, until it goes through: the form is written only once the
        // stored draft is known (what was typed meanwhile is then merged with it, as text typed during a read).
        var failedReads = 0
        var restored: FutachaDraftRestore? = null
        while (true) {
            // Read (and tried again) only while the screen is shown: a stopped screen is read when it comes back.
            screenShown.awaitShown()
            try {
                restored = FutachaDraftWriter.run {
                    markedSending = readFutachaSendMark(store, owner)
                    loadFutachaDraft(store, fileSystem, owner, session)
                }
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failedReads == 0) {
                    Logger.e(FUTACHA_DRAFT_TAG, "Failed to read the draft", failure)
                    latestMessage(FUTACHA_DRAFT_LOAD_FAILED_NOTICE)
                }
                delay(futachaDraftReadRetryMillis(++failedReads))
            }
        }
        val current = formOfOwner.read()
        if (restored != null && current.hasDraftContent()) {
            // Typed while the stored draft was still being read (audit L31: the stored text was then overwritten 1.5 s
            // later). Both are kept: what was typed goes after the stored text, an empty field takes the stored value.
            formOfOwner.restore(mergeFutachaDraftFields(restored.fields, formAtRead(current)))
            session.lastEnqueued = null
            // Told here too (re-audit L31): the stored picture could not be read, or the one chosen since replaced it.
            when {
                restored.attachmentLost -> latestMessage(FUTACHA_DRAFT_ATTACHMENT_LOST_NOTICE)
                restored.fields.image != null && current.image != null -> latestMessage(FUTACHA_DRAFT_ATTACHMENT_REPLACED_NOTICE)
            }
        } else if (restored != null) {
            formOfOwner.restore(restored.fields)
            if (restored.attachmentLost) latestMessage(FUTACHA_DRAFT_ATTACHMENT_LOST_NOTICE)
            session.lastEnqueued = formOfOwner.read()
        } else if (!current.hasDraftContent()) {
            // Nothing stored and nothing typed: opening the screen writes nothing.
            session.lastEnqueued = current
        }
        if (markedSending) {
            session.sendMarked = true
            // The screen made again while the send is still in flight: the send ends it as usual.
            if (formOfOwner.sending() == null) {
                latestMessage(FUTACHA_DRAFT_SEND_UNKNOWN_NOTICE)
                enqueueSendMark(inFlight = false)
            }
        }
        session.loaded = true
        compared = true
        var wasOpen = formOfOwner.isOpen()
        snapshotFlow { Triple(formOfOwner.read(), formOfOwner.isOpen(), formOfOwner.sending()) }.collectLatest { (fields, open, sending) ->
            heldPicture = fields.image != null
            val closed = wasOpen && !open
            wasOpen = open
            if (sending?.isStillShownBy(fields) == true) {
                // Being sent: the stored draft stays until the post is known to have gone (the form is then cleared and
                // the draft goes with it), and it is marked as being sent, so a start after the app ended meanwhile says
                // it may have gone. Before, the draft went here, and an end of the app before a failure wrote it again
                // lost what was not sent.
                enqueueWrite(fields)
                enqueueSendMark(inFlight = true)
                return@collectLatest
            }
            if (sending == null) enqueueSendMark(inFlight = false)
            if (!closed) delay(FUTACHA_DRAFT_DEBOUNCE_MILLIS)
            enqueueWrite(fields)
        }
    }
    DisposableEffect(owner, store) {
        onDispose {
            // The form is written as it is, a send in flight too (it is not known to have gone; its mark stays).
            val leftWith = formOfOwner.read()
            if (latestEnabled && session.loaded) {
                enqueueWrite(leftWith)
            } else if (latestEnabled && !session.loaded) {
                // Left while the stored draft was still being read: what was typed is merged with it and written after
                // that read, in the same queue (audit 2026-12-08 G09: it used to be dropped).
                val typed = leftWith
                if (typed.hasDraftContent()) {
                    FutachaDraftWriter.enqueue {
                        writeFutachaDraftTypedWhileLoading(store, fileSystem, owner, session, formAtRead(typed)) { failure ->
                            Logger.e(FUTACHA_DRAFT_TAG, "Failed to keep the draft typed while it was read", failure)
                        }
                    }
                }
            }
            session.loaded = false
        }
    }
}

/** The wait before the [failedReads]th read of a stored draft is tried again: 1 s, doubling, at most 30 s. */
internal fun futachaDraftReadRetryMillis(failedReads: Int): Long =
    (1_000L shl (failedReads - 1).coerceIn(0, 5)).coerceAtMost(30_000L)

/** Whether a send of [owner]'s form is marked as in flight; an unreadable mark is logged and read as none. */
private suspend fun readFutachaSendMark(store: ClassicStore, owner: FutachaDraftOwner): Boolean = try {
    store.loadSharedData()[futachaSendInFlightKey(owner)] != null
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Throwable) {
    Logger.e(FUTACHA_DRAFT_TAG, "Failed to read the mark of a send", failure)
    false
}

/** The mark of a send of [owner]'s form in flight (shared data: no backup carries it). */
internal fun futachaSendInFlightKey(owner: FutachaDraftOwner): String =
    com.valoser.futacha.shared.classic.CLASSIC_SHARED_DATA_KEY_PREFIX + "futacha.sending." +
        (if (owner is FutachaDraftOwner.Reply) "reply." else "build.") + owner.key

private const val FUTACHA_SEND_IN_FLIGHT = "1"

/** Told when a form opens whose send was in flight when the app ended: it may have been posted. */
internal const val FUTACHA_DRAFT_SEND_UNKNOWN_NOTICE =
    "前回はこの書き込みを送っている途中で終わりました。送れたかどうかをスレで確かめてから送ってください"
