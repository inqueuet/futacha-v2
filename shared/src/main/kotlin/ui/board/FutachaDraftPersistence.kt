package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.ui.awaitShown
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.util.charactersLostFrom
import com.valoser.futacha.shared.util.startOfTextWithLostRest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.DraftChange
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.KeptDraftPicture
import com.valoser.futacha.shared.state.classicstore.readKeptDraftPicture
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.NewestWriteQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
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
internal const val FUTACHA_DRAFT_ATTACHMENT_JOINED_NOTICE = "保存していた下書きの続きに書き足しました。前の添付も付いています"
internal const val FUTACHA_DRAFT_ATTACHMENT_NOT_READ_NOTICE = "下書きの添付ファイルを今は読み込めませんでした。添付は下書きに残しています"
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
 * ([startOfTextWithLostRest]) and the stored text holds that start: then the stored one is taken. It is the whole text when
 * it is as long as the form's was; else it may be an earlier one, and that is told ([takesAnEarlierText]).
 */
private fun wholeOf(formText: String, storedText: String): String =
    if (startOfTextWithLostRest(formText)?.let(storedText::startsWith) == true) storedText else formText

/** Whether [mergeFutachaDraftFields] takes a stored text that is not the one the form lost the rest of. */
internal fun takesAnEarlierText(stored: FutachaDraftFields, form: FutachaFormAtRead): Boolean =
    listOf(form.fields.name to stored.name, form.fields.email to stored.email, form.fields.subject to stored.subject, form.fields.comment to stored.comment)
        .any { (formText, storedText) ->
            val start = startOfTextWithLostRest(formText)
            start != null && storedText.startsWith(start) && storedText.length != start.length + charactersLostFrom(formText)
        }

/**
 * What is told of the stored draft's picture when the form was not empty: the one chosen since took its place, or it now
 * goes with words that were typed before it was seen (it went out with them unnoticed). Null: nothing to tell.
 */
internal fun joinedPictureNotice(stored: FutachaDraftFields, form: FutachaFormAtRead): String? = when {
    stored.image == null -> null
    form.fields.image != null -> FUTACHA_DRAFT_ATTACHMENT_REPLACED_NOTICE
    form is FutachaFormAtRead.TypedWhileReading -> FUTACHA_DRAFT_ATTACHMENT_JOINED_NOTICE
    else -> null
}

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
    /**
     * Whether the stored draft has been read (or found to be none). Until then nothing is written: a form whose read
     * failed wrote its text over the stored draft (keeping only its delete key), and the stored text and picture were lost.
     */
    var storedDraftRead: Boolean = false
    /** Main thread only: whether the form has been compared with the record. */
    var loaded: Boolean by mutableStateOf(false)
    /** What was last handed to the writer; cleared by the writer when that could not be written for want of a tab / board. */
    @kotlin.concurrent.Volatile
    var lastEnqueued: FutachaDraftFields? = null
    /**
     * The stored draft has a picture that could not be read this time (whether it is a handwriting is kept with it): the
     * form shows none, and that is not the person taking it off. The record and the file stay until another is chosen.
     */
    @kotlin.concurrent.Volatile
    var pictureNotRead: PictureNotRead? = null
}

internal data class PictureNotRead(val isHandwriting: Boolean)

internal data class FutachaDraftRestore(val fields: FutachaDraftFields, val attachmentLost: Boolean, val updatedAtEpochMillis: Long)

/** [NoOwner]: the tab / board is not in the store yet, so the form stays in memory only (and is tried again later). */
internal enum class FutachaDraftWrite { Saved, Deleted, Skipped, NoOwner }

private data class StoredFutachaDraft(
    val name: String, val email: String, val subject: String, val comment: String,
    val attachmentUri: String?, val attachmentIsHandwriting: Boolean, val deleteKey: String, val updatedAtEpochMillis: Long
)

private suspend fun readStoredDraft(store: ClassicStore, owner: FutachaDraftOwner): StoredFutachaDraft? = when (owner) {
    is FutachaDraftOwner.Reply -> store.loadDraft(owner.key)?.let {
        StoredFutachaDraft(it.name, it.email, it.subject, it.comment, it.attachmentUri, it.attachmentIsHandwriting, it.deleteKey, it.updatedAtEpochMillis)
    }
    is FutachaDraftOwner.Build -> store.loadBuildDraft(owner.key)?.let {
        StoredFutachaDraft(it.name, it.email, it.subject, it.comment, it.attachmentUri, it.attachmentIsHandwriting, it.deleteKey, it.updatedAtEpochMillis)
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
    val read = stored.attachmentUri?.let { locator -> fileSystem?.let { readKeptDraftPicture(it, locator) } }
    session.pictureNotRead = null
    val image = when (read) {
        is KeptDraftPicture.Whole -> read.image.copy(isHandwriting = stored.attachmentIsHandwriting)
        is KeptDraftPicture.NotRead -> {
            Logger.e(FUTACHA_DRAFT_TAG, "A draft's picture could not be read; it stays kept", read.cause)
            session.pictureNotRead = PictureNotRead(stored.attachmentIsHandwriting)
            null
        }
        KeptDraftPicture.Gone, null -> null
    }
    session.image = image
    val fields = FutachaDraftFields(stored.name, stored.email, stored.subject, stored.comment, image)
    val lost = stored.attachmentUri != null && image == null
    return if (fields.hasDraftContent() || lost) FutachaDraftRestore(fields, lost, stored.updatedAtEpochMillis) else null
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
@com.valoser.futacha.shared.util.OutlivesTheScreen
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
    val image = fields.image
    // The picture is the form's to write only when the person changed it since it was read (chose one, or took it off).
    // Otherwise the row keeps what it holds when written: one that could not be read here, or one another mode set
    // since. Before, the write put back the picture this screen read, or none, over it.
    // A picture whose file was found gone (named, neither read nor unreadable) is let go of, as taking it off.
    val pictureGone = session.locator != null && session.image == null && session.pictureNotRead == null
    val pictureChanged = image !== session.image || pictureGone
    var written: String? = null
    if (pictureChanged && image != null) {
        written = fileSystem?.let { persistCompatPostAttachment(it, owner.key, image).getOrThrow() }
    }
    val picture = if (pictureChanged) FutachaDraftPicture.Set(written, image?.isHandwriting == true) else FutachaDraftPicture.AsStored
    // The picture this screen read: taking it off takes only that one, not one another mode set since.
    val readUri = session.locator
    var replaced: String? = null
    var kept: String? = null
    val change = try {
        // One change with the read: the delete key, which としあき(仮) writes, is the row's as it is now, never one read
        // before (a key changed since, or a row removed since, was written back from this screen's copy).
        fun <T> decide(stored: T?, uriOf: (T) -> String?, rowOf: (uri: String?, handwriting: Boolean) -> T, handwritingOf: (T) -> Boolean): DraftChange<T> {
            val storedUri = stored?.let(uriOf)
            val (uri, handwriting) = when (picture) {
                FutachaDraftPicture.AsStored -> storedUri to (stored?.let(handwritingOf) == true)
                is FutachaDraftPicture.Set ->
                    if (picture.uri == null && storedUri != null && storedUri != readUri) storedUri to (stored?.let(handwritingOf) == true)
                    else picture.uri to (picture.uri != null && picture.isHandwriting)
            }
            replaced = storedUri?.takeIf { it != uri }
            kept = uri
            return if (!fields.hasDraftContent() && uri == null) DraftChange.Remove else DraftChange.Store(rowOf(uri, handwriting))
        }
        when (owner) {
            is FutachaDraftOwner.Reply -> store.changeDraft(owner.key) { stored ->
                decide(stored, { it.attachmentUri }, { uri, handwriting ->
                    ClassicReplyDraft(
                        tabKey = owner.key, name = fields.name, email = fields.email, subject = fields.subject,
                        comment = fields.comment, attachmentUri = uri, attachmentIsHandwriting = handwriting,
                        deleteKey = stored?.deleteKey.orEmpty(), updatedAtEpochMillis = nowEpochMillis
                    )
                }, { it.attachmentIsHandwriting })
            }
            is FutachaDraftOwner.Build -> store.changeBuildDraft(owner.key) { stored ->
                decide(stored, { it.attachmentUri }, { uri, handwriting ->
                    ClassicBuildDraft(
                        boardKey = owner.key, name = fields.name, email = fields.email, subject = fields.subject,
                        comment = fields.comment, attachmentUri = uri, attachmentIsHandwriting = handwriting,
                        deleteKey = stored?.deleteKey.orEmpty(), updatedAtEpochMillis = nowEpochMillis
                    )
                }, { it.attachmentIsHandwriting })
            }
        }
    } catch (failure: Throwable) {
        cleanUpAfter(failure) { deleteAttachmentFile(fileSystem, written) }
        throw failure
    }
    session.locator = kept
    when (picture) {
        // The form still shows the picture it had: it stays the one compared with, whatever the row holds now.
        FutachaDraftPicture.AsStored -> if (kept == null) session.pictureNotRead = null
        is FutachaDraftPicture.Set -> {
            session.image = if (kept != null) image else null
            session.pictureNotRead = null
        }
    }
    // The files the row no longer names go once the row is written: the one it named, and the one this screen read
    // (when another mode named another picture since, ours is named by nothing).
    setOfNotNull(replaced, readUri).minus(setOfNotNull(kept)).forEach { deleteAttachmentFile(fileSystem, it) }
    return when (change) {
        DraftChange.Remove -> FutachaDraftWrite.Deleted
        is DraftChange.Store, DraftChange.Leave -> FutachaDraftWrite.Saved
    }
}

/** What a futacha draft write does with the row's picture ([persistFutachaDraft]). */
private sealed interface FutachaDraftPicture {
    /** The person did not change the picture: the row keeps the one it holds when written. */
    data object AsStored : FutachaDraftPicture
    /** The person chose [uri]'s picture (written for this write), or took it off (null). */
    data class Set(val uri: String?, val isHandwriting: Boolean) : FutachaDraftPicture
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
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun writeEnqueuedFutachaDraft(
    session: FutachaDraftSession,
    fields: FutachaDraftFields,
    @com.valoser.futacha.shared.util.OutlivesTheScreen write: suspend () -> FutachaDraftWrite,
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
@com.valoser.futacha.shared.util.OutlivesTheScreen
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

/** The drafts' one queue, outliving the screens: writes, the marks of sends, and the reads that come after them. */
internal val FutachaDraftWriter = NewestWriteQueue(FUTACHA_DRAFT_TAG)

/**
 * What one send took from its form: every field and its picture, fixed when the send began. The draft store keeps it
 * apart from what is written in the form after that (a later edit of the same form, while it is in flight).
 */
internal class FutachaSendAttempt(private val sent: FutachaDraftFields) {
    /**
     * Whether [fields] still shows only what this send took (nothing edited since). The stored draft is kept while the
     * send is in flight (it may not go through), and the send is recorded ([FutachaSendRecord]). The picture is
     * compared by what it is, not by object ([samePostPicture]).
     */
    fun isStillShownBy(fields: FutachaDraftFields): Boolean =
        fields.name == sent.name && fields.email == sent.email && fields.subject == sent.subject &&
            fields.comment == sent.comment && samePostPicture(fields.image, sent.image)

    /**
     * Whether [fields], of a form made again since, are the sent text come back: its picture may be missing (the saved
     * state cannot carry one).
     */
    fun isTextOf(fields: FutachaDraftFields): Boolean = fields.subject == sent.subject && fields.comment == sent.comment &&
        (fields.image == null || samePostPicture(fields.image, sent.image))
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
    /** Where this form's sends are recorded; filled while its draft is kept here. No default. */
    val sendRecord: FutachaSendRecord,
)

/** The draft fields of a reply form: the picture kept is the restored one until the form took it. */
internal fun ThreadReplyDraft.toDraftFields(): FutachaDraftFields =
    // SanitizedAttachment step 5 (design 3, 4-2): the picture kept is the restored one until the form took it.
    FutachaDraftFields(name, email, subject, comment, pendingInput ?: imageData?.image)

/** The reply form of the thread screen. A restored draft keeps a name / mail already in the form. */
internal fun futachaReplyDraftFormBinding(
    binding: ThreadReplyDialogStateBinding,
    sending: () -> FutachaSendAttempt?,
    sendRecord: FutachaSendRecord,
): FutachaDraftFormBinding =
    FutachaDraftFormBinding(
        sending = sending,
        sendRecord = sendRecord,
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
    sendRecord: FutachaSendRecord,
): FutachaDraftFormBinding = FutachaDraftFormBinding(
    sending = sending,
    sendRecord = sendRecord,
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

/**
 * The record of this form's sends ([FutachaSendRecord]): the send writes it before its request and ends it; the draft
 * effect reads what an earlier process left, and ends an accepted send's record once the emptied draft is written. The
 * form's sends are recorded while its draft is kept here (and only then: nothing else reads the record).
 */
@Composable
private fun FutachaSendRecordKept(
    record: FutachaSendRecord,
    sendMarks: com.valoser.futacha.shared.ui.picker.PostSendMarks,
    sendKey: com.valoser.futacha.shared.ui.picker.PostSendKey,
    enabled: Boolean,
) {
    DisposableEffect(record, sendMarks, sendKey, enabled) {
        record.keptBy(sendMarks.takeIf { enabled }, sendKey)
        onDispose { record.keptBy(null, null) }
    }
}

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
    // Writes queued later (after the read, at the dispose) go to the file system of the newest composition.
    val latestFileSystem by rememberUpdatedState(fileSystem)
    val session = remember(owner, store) { FutachaDraftSession() }
    val screenShown = com.valoser.futacha.shared.ui.rememberScreenShown()
    // Whether this form has been compared with the stored draft. Saved with the form, so a form that comes back from the
    // saved state (a kill, the screen made again) is known to hold that draft and the edits since.
    var compared by rememberSaveable(owner.key, owner is FutachaDraftOwner.Reply) { mutableStateOf(false) }
    // Whether the form held a picture when last seen. Saved with the form (the picture itself is not), so a picture the
    // person removed before the app ended is told from one the saved state could not carry.
    var heldPicture by rememberSaveable(owner.key, owner is FutachaDraftOwner.Reply) { mutableStateOf(false) }
    // When the form was last seen changed. An emptied form that comes back empty after a kill was emptied by the person,
    // unless the stored draft is newer than that (written by another mode since).
    var changedAt by rememberSaveable(owner.key, owner is FutachaDraftOwner.Reply) { mutableLongStateOf(0L) }
    fun formAtRead(fields: FutachaDraftFields): FutachaFormAtRead =
        if (compared) FutachaFormAtRead.Restored(fields, heldPicture = fields.image != null || heldPicture)
        else FutachaFormAtRead.TypedWhileReading(fields)
    val sendMarks = remember(store) { com.valoser.futacha.shared.ui.picker.PostSendMarks(store) }
    val sendKey = remember(owner) { com.valoser.futacha.shared.ui.picker.PostSendKey.futacha(owner is FutachaDraftOwner.Reply, owner.key) }
    FutachaSendRecordKept(formOfOwner.sendRecord, sendMarks, sendKey, enabled)
    FutachaSendEndTaken(sendKey, formOfOwner, ready = { !latestEnabled || session.loaded }, onMessage)
    fun enqueueWrite(fields: FutachaDraftFields) {
        if (!session.loaded || fields == session.lastEnqueued) return
        session.lastEnqueued = fields
        // Asked now: only a write asked once the send was taken holds what came after it (an emptied form, or text
        // written since). A form made again during the send can still show the sent text: its write ends nothing.
        val endsAcceptedRecord = com.valoser.futacha.shared.ui.picker.PostSendsInThisProcess.awaitsDraftClear(sendKey) &&
            FutachaFormSends.ended(sendKey)?.let { it.accepted && it.send.attempt.isStillShownBy(fields) } != true
        FutachaDraftWriter.write(session) {
            writeEnqueuedFutachaDraft(session, fields, write = {
                persistFutachaDraft(store, latestFileSystem, owner, fields, session).also { written ->
                    // Stored (written or removed): the sent text is gone from the draft. Skipped and no owner say nothing.
                    when (written) {
                        FutachaDraftWrite.Saved, FutachaDraftWrite.Deleted -> if (endsAcceptedRecord) sendMarks.sentDraftCleared(sendKey)
                        FutachaDraftWrite.Skipped, FutachaDraftWrite.NoOwner -> Unit
                    }
                }
            }) { failure ->
                Logger.e(FUTACHA_DRAFT_TAG, "Failed to keep the draft", failure)
                latestMessage("下書きを保存できませんでした")
            }
        }
    }
    LaunchedEffect(owner, store, enabled) {
        session.loaded = false
        if (!enabled) return@LaunchedEffect
        // Read in the same turn of the queue as the draft (no later hop delays the form's start): what an earlier process
        // left of a send of this form. A record that cannot be read is read again with the draft, never taken for none.
        var leftover: com.valoser.futacha.shared.ui.picker.PostSendLeftover = com.valoser.futacha.shared.ui.picker.PostSendLeftover.None
        // A read that fails is tried again, ever more slowly, until it goes through: the form is written only once the
        // stored draft is known (what was typed meanwhile is then merged with it, as text typed during a read).
        var failedReads = 0
        var restored: FutachaDraftRestore? = null
        while (true) {
            // Read (and tried again) only while the screen is shown: a stopped screen is read when it comes back.
            screenShown.awaitShown()
            try {
                restored = FutachaDraftWriter.answer {
                    leftover = sendMarks.leftover(sendKey)
                    if (leftover == com.valoser.futacha.shared.ui.picker.PostSendLeftover.NotRead) throw java.io.IOException("a send's record not read")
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
        // (A form that held a picture is not empty: the saved state cannot carry it.)
        val emptiedSince = compared && !heldPicture && restored != null && !current.hasDraftContent() && !restored.attachmentLost &&
            restored.updatedAtEpochMillis <= changedAt
        if (emptiedSince) {
            // Emptied just before the app ended, and not written yet: the draft goes now instead of coming back.
            session.lastEnqueued = null
        } else if (restored != null && current.hasDraftContent()) {
            // Typed while the stored draft was still being read (audit L31: the stored text was then overwritten 1.5 s
            // later). Both are kept: what was typed goes after the stored text, an empty field takes the stored value.
            formOfOwner.restore(mergeFutachaDraftFields(restored.fields, formAtRead(current)))
            session.lastEnqueued = null
            if (takesAnEarlierText(restored.fields, formAtRead(current))) latestMessage(FUTACHA_DRAFT_EARLIER_TEXT_NOTICE)
            // Told here too (re-audit L31): the stored picture could not be read, or the one chosen since replaced it.
            when {
                restored.attachmentLost -> latestMessage(if (session.pictureNotRead != null) FUTACHA_DRAFT_ATTACHMENT_NOT_READ_NOTICE else FUTACHA_DRAFT_ATTACHMENT_LOST_NOTICE)
                else -> joinedPictureNotice(restored.fields, formAtRead(current))?.let { latestMessage(it) }
            }
        } else if (restored != null) {
            formOfOwner.restore(restored.fields)
            if (restored.attachmentLost) latestMessage(if (session.pictureNotRead != null) FUTACHA_DRAFT_ATTACHMENT_NOT_READ_NOTICE else FUTACHA_DRAFT_ATTACHMENT_LOST_NOTICE)
            session.lastEnqueued = formOfOwner.read()
        } else if (!current.hasDraftContent()) {
            // Nothing stored and nothing typed: opening the screen writes nothing.
            session.lastEnqueued = current
        }
        // A send of this form still running in this process (the screen made again) is no leftover: its record stays
        // for the send to end. Told once, as ふたちゃ tells, then removed. One that ended in this process while no screen
        // of the form was up is told with its own words ([FutachaSendEndTaken]), not as something left from before.
        if (leftover.shown.isNotEmpty() && FutachaFormSends.ended(sendKey) == null) { latestMessage(leftover.shown); sendMarks.seen(sendKey) }
        session.loaded = true
        compared = true
        var wasOpen = formOfOwner.isOpen()
        var lastSeen: FutachaDraftFields? = null
        var wasSending = false
        snapshotFlow { Triple(formOfOwner.read(), formOfOwner.isOpen(), formOfOwner.sending() ?: FutachaFormSends.running(sendKey)?.attempt) }.collectLatest { (fields, open, sending) ->
            heldPicture = fields.image != null
            if (lastSeen != null && lastSeen != fields) changedAt = Clock.System.now().toEpochMilliseconds()
            lastSeen = fields
            val closed = wasOpen && !open
            wasOpen = open
            // The send just ended: what the form holds now (emptied after a post that went) is written at once, so the
            // record of an accepted send is not left for a kill in the wait.
            val sendEnded = wasSending && sending == null
            wasSending = sending != null
            if (sending?.isStillShownBy(fields) == true) {
                // Being sent: the stored draft stays until the post is known to have gone (the form is then cleared and
                // the draft goes with it), and it is marked as being sent, so a start after the app ended meanwhile says
                // it may have gone. Before, the draft went here, and an end of the app before a failure wrote it again
                // lost what was not sent.
                enqueueWrite(fields)
                return@collectLatest
            }
            if (!closed && !sendEnded) delay(FUTACHA_DRAFT_DEBOUNCE_MILLIS)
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
                        writeFutachaDraftTypedWhileLoading(store, latestFileSystem, owner, session, formAtRead(typed)) { failure ->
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

/** The key of [owner]'s form's send record ([com.valoser.futacha.shared.ui.picker.PostSendKey.futacha]). */
internal fun futachaSendInFlightKey(owner: FutachaDraftOwner): String =
    com.valoser.futacha.shared.ui.picker.PostSendKey.futacha(owner is FutachaDraftOwner.Reply, owner.key).storageKey

/** Told when the rest of a long text was lost with the app and the stored draft that took its place is not the same text. */
internal const val FUTACHA_DRAFT_EARLIER_TEXT_NOTICE =
    "アプリが閉じられたため、前に保存した下書きに戻しました。最後に書いた分が抜けていることがあります"

/** Told when a form opens whose send was in flight when the app ended: it may have been posted. */
internal const val FUTACHA_DRAFT_SEND_UNKNOWN_NOTICE = com.valoser.futacha.shared.ui.picker.POST_SEND_UNKNOWN_NOTICE
