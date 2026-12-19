@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import kotlinx.coroutines.async
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.parser.messageHtmlToLines
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys

/** What a posting screen is writing: a reply to the open thread, or a new thread on a board. */
internal sealed interface FutaberPostTarget {
    val boardId: String

    /** Key of the draft kept for this target. */
    val draftKey: String

    data class Reply(override val boardId: String, val threadId: String, val threadTitle: String) : FutaberPostTarget {
        override val draftKey: String get() = "r:$boardId:$threadId"
    }

    data class CreateThread(override val boardId: String) : FutaberPostTarget {
        override val draftKey: String get() = "c:$boardId"
    }
}

internal fun futaberPostTargetToStrings(target: FutaberPostTarget?): List<String> = when (target) {
    null -> emptyList()
    is FutaberPostTarget.Reply -> listOf("r", target.boardId, target.threadId, target.threadTitle)
    is FutaberPostTarget.CreateThread -> listOf("c", target.boardId)
}

internal fun futaberPostTargetFromStrings(parts: List<String>): FutaberPostTarget? = when {
    parts.size == 4 && parts[0] == "r" -> FutaberPostTarget.Reply(parts[1], parts[2], parts[3])
    parts.size == 2 && parts[0] == "c" -> FutaberPostTarget.CreateThread(parts[1])
    else -> null
}

/**
 * The text of an unsent post. The bytes of an attachment never go into the settings storage: with the extension
 * "下書きに添付も残す" on, the file is kept in the app's private storage and only its place ([attachmentLocator]) is noted
 * here (FutaberStoredState.kt). Both fields have defaults that are not written, so a draft without a file reads and writes
 * exactly as before, and an older app reads a newer value (it ignores the unknown fields).
 */
@Serializable
internal data class FutaberDraft(
    val key: String,
    val subject: String = "",
    val comment: String = "",
    val updatedAt: Long = 0L,
    val attachmentLocator: String? = null,
    val attachmentIsHandwriting: Boolean = false
) {
    val isEmpty: Boolean get() = subject.isBlank() && comment.isBlank() && attachmentLocator == null
}

/**
 * How many drafts a read takes; the rest of a longer stored list is kept aside, not dropped ([readFutaberDrafts]).
 * A write never pushes a draft out by count: a draft is the person's unsent words.
 */
internal const val FUTABER_DRAFT_MAX_COUNT = 500

/**
 * The most the stored drafts may take, as JSON characters: what one stored setting holds
 * ([com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS]). A save past it is refused as a whole and
 * the person is told while the text is still in the field ([futaberEditDrafts]); no draft is cut or pushed out to make room.
 */
internal const val FUTABER_DRAFT_STORE_MAX_CHARS = com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS

/** The subject field takes no more than this (the field refuses more, so a draft never holds a longer one to cut). */
internal const val FUTABER_DRAFT_MAX_SUBJECT_CHARS = 100

/** Said when a draft could not be kept because the stored drafts are full. The text stays in the writing field. */
internal const val FUTABER_DRAFT_NOT_SAVED_NOTICE = "下書きを保存できませんでした（下書きが多すぎます）。送るか、いらない下書きを消してください"
private val draftJson = Json { ignoreUnknownKeys = true }

/**
 * The first [limit] characters, never cutting an emoji or another character outside the BMP in half (a lone surrogate
 * is not valid text and breaks the encoding on the way to the server): a cut that would fall between the two halves
 * of a pair stops one character earlier.
 */
internal fun String.futaberTakeChars(limit: Int): String = cutText(limit)

internal fun encodeFutaberDrafts(drafts: List<FutaberDraft>): String =
    draftJson.encodeToString(ListSerializer(FutaberDraft.serializer()), drafts)

/**
 * A damaged or unknown stored value reads as no drafts rather than failing. Each draft is read on its own: one that does
 * not read is left out and the others kept (one bad entry used to read as no drafts, and the next save wrote that over
 * every draft).
 */
internal fun decodeFutaberDrafts(stored: String?): List<FutaberDraft> = readFutaberDrafts(stored).items

/** The stored drafts and whether every row was kept: a repeat, a blank key or a row past the count is not whole. */
internal fun readFutaberDrafts(stored: String?): com.valoser.futacha.shared.classic.StoredListRead<FutaberDraft> {
    if (stored.isNullOrBlank()) return com.valoser.futacha.shared.classic.StoredListRead.Whole(emptyList())
    val root = runCatching { draftJson.parseToJsonElement(stored) as? kotlinx.serialization.json.JsonArray }.getOrNull()
        ?: return com.valoser.futacha.shared.classic.StoredListRead.Unreadable
    val decoded = root.mapNotNull { runCatching { draftJson.decodeFromJsonElement(FutaberDraft.serializer(), it) }.getOrNull() }
    val kept = decoded.filter { it.key.isNotBlank() }
        .distinctBy { it.key }
        .take(FUTABER_DRAFT_MAX_COUNT)
    return com.valoser.futacha.shared.classic.storedListRead(root.size, decoded, kept)
}

/**
 * [drafts] with [draft] saved as the newest: an empty draft removes its entry and an older entry for the same target is
 * replaced. Nothing is cut and nothing is pushed out: the size is decided once, where the drafts are written
 * ([futaberEditDrafts]).
 */
internal fun futaberUpsertDraft(drafts: List<FutaberDraft>, draft: FutaberDraft): List<FutaberDraft> {
    val others = drafts.filterNot { it.key == draft.key }
    if (draft.isEmpty) return others
    return listOf(draft) + others
}

internal fun futaberDraftFor(drafts: List<FutaberDraft>, key: String): FutaberDraft? =
    drafts.firstOrNull { it.key == key }

/** `>`-prefixed copy of the post's own lines (earlier quotes and blank lines are left out). */
internal fun futaberQuoteBody(post: Post): String =
    messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN))
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith(">") && !it.startsWith("＞") }
        .joinToString("\n") { ">$it" }

/** `>No.123`: quotes the post by its number only. */
internal fun futaberQuoteByNumber(post: Post): String = ">No.${post.id}"

/** Only the post's last line, quoted. */
internal fun futaberQuoteLastLine(post: Post): String =
    messageHtmlToLines(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN))
        .map { it.trim() }
        .lastOrNull { it.isNotEmpty() && !it.startsWith(">") && !it.startsWith("＞") }
        ?.let { ">$it" }
        .orEmpty()

/** [quote] added on its own line(s) after what is already written, ready to type under. */
internal fun futaberAppendQuote(comment: String, quote: String): String {
    if (quote.isBlank()) return comment
    val separator = if (comment.isEmpty() || comment.endsWith("\n")) "" else "\n"
    return comment + separator + quote + "\n"
}

/** What the write screen shows under the text box: lines and bytes as they will be sent. */
internal data class FutaberPostCounts(val lines: Int, val bytes: Int)

internal fun futaberPostCounts(lines: Int, bytes: Int) = FutaberPostCounts(lines, bytes)

/** Name, mail and the send confirmation, kept for every post (not per draft). */
internal data class FutaberPostSettings(
    val name: String = "",
    val email: String = "",
    val confirmBeforeSend: Boolean = true,
    /** L-B8 (C43): 書き込み設定「画像の品質」 (高品質 = as before, the default). */
    val imageQuality: FutaberImageQuality = FutaberImageQuality.High
) {
    companion object {
        fun from(preferences: Map<String, String>) = FutaberPostSettings(
            name = preferences[FutaberPreferenceKeys.POST_NAME].orEmpty(),
            email = preferences[FutaberPreferenceKeys.POST_EMAIL].orEmpty(),
            confirmBeforeSend = preferences[FutaberPreferenceKeys.POST_CONFIRM] != "OFF",
            imageQuality = FutaberImageQuality.fromPersisted(preferences[FutaberPreferenceKeys.POST_IMAGE_QUALITY])
        )
    }
}

/** 送信中に別の宛先の書き込み画面を開こうとした時（監査M13）。 */
/** The write screen's held text and file are [target]'s (they follow the last write screen opened; re-audit L1). */
internal fun futaberHeldTextBelongsTo(ownerKey: String?, target: FutaberPostTarget): Boolean = ownerKey == target.draftKey

/** A write screen for [target] is not opened while a post to another target is being sent (audit M13, re-audit M13). */
internal fun futaberPostRefusedWhileSending(postInFlight: String?, target: FutaberPostTarget): Boolean =
    postInFlight != null && postInFlight != target.draftKey

/**
 * An AI draft command is refused while any post is being sent (L111): the write screen locks its own input then, and
 * a draft added to the post in flight was cleared when that post succeeded. A person's own opening keeps
 * [futaberPostRefusedWhileSending].
 */
internal fun futaberAiDraftRefusedWhileSending(postInFlight: String?): Boolean = postInFlight != null

internal const val FUTABER_POST_IN_FLIGHT_NOTICE = "書き込みを送信中です。終わってからもう一度お試しください"

/** 送信中に書き込み画面が外れ（板の削除など）、その後に送信が済んだ時（監査M13）。 */
internal const val FUTABER_POST_SENT_AWAY_NOTICE = "書き込みました"

/** 送信中に書き込み画面が外れ、その後に送信が失敗した時（監査M13）。 */
internal fun futaberPostFailedAwayNotice(error: Throwable): String =
    com.valoser.futacha.shared.ui.board.postFailureMessage(error) { "書き込みできませんでした：${it.message ?: "送信に失敗しました"}" }

/** What the open 書き込み画面 shows for a post that was not accepted. */
internal fun futaberPostFailureMessage(error: Throwable): String =
    com.valoser.futacha.shared.ui.board.postFailureMessage(error) { it.message ?: "送信に失敗しました" }

/**
 * 書き込みを[scope]（書き込み画面より長く続く）で送り、結果を返す（監査M13）。待っている側（書き込み画面）が取り消されても送信は
 * 最後まで行う。送り終えた時に書き込み画面が外れていれば（[screenStillOpen]が偽）、結果は[onSentAway]・[onFailedAway]で知らせる。
 */
internal suspend fun <T> futaberSendOutlivingScreen(
    scope: kotlinx.coroutines.CoroutineScope,
    send: suspend () -> Result<T>,
    screenStillOpen: () -> Boolean,
    onSentAway: (T) -> Unit,
    onFailedAway: (Throwable) -> Unit
): Result<T> {
    // Phase 14 7-6 (12-C2): the あいもげ 2nd and 3rd pictures the form fixed when it sent (withAimogeExtras) ride in
    // this coroutine's context; the send in [scope] takes them along, as the repository no longer looks elsewhere.
    val extras = kotlinx.coroutines.currentCoroutineContext()[com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures]
        ?: kotlin.coroutines.EmptyCoroutineContext
    val sending = scope.async(extras) {
        val result = try {
            send()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
        if (!screenStillOpen()) result.onSuccess(onSentAway).onFailure(onFailedAway)
        result
    }
    return sending.await()
}
