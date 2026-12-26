package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.DriveFolderUpload
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.ui.futaber.FutaberAttachment
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.futaber.AttachmentRequest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.random.Random
import com.valoser.futacha.shared.util.fieldEdit

/** 書き込み先：返信（スレッド）かスレ立て（板）。 */
internal sealed interface FtutterPostTarget {
    val boardId: String

    data class Reply(override val boardId: String, val threadId: String) : FtutterPostTarget
    data class Create(override val boardId: String) : FtutterPostTarget
}

/**
 * 下書き（原作 KakikomiData：題名・名前・メール・コメント。削除キーは含まない）。原作は添付のパスも持つが、
 * ここでは添付の中身を保存しない（閉じると外れる）。
 */
@Serializable
internal data class FtutterDraft(
    val title: String = "",
    val name: String = "",
    val mail: String = "",
    val comment: String = "",
    /** Recovery hint only; never opened automatically as an attachment. */
    val sourceAttachmentPath: String = ""
) {
    val isEmpty: Boolean get() = title.isEmpty() && name.isEmpty() && mail.isEmpty() && comment.isEmpty() && sourceAttachmentPath.isEmpty()
}

private val draftJson = Json { ignoreUnknownKeys = true }
private val draftsSerializer = MapSerializer(String.serializer(), FtutterDraft.serializer())

/** 下書きの鍵：返信はスレッドのURL、スレ立ては板のURL（原作はスレッドのデータ・板のデータに持つ）。 */
internal fun ftutterDraftKey(target: FtutterPostTarget, boardUrl: String): String = when (target) {
    is FtutterPostTarget.Reply -> "res:" + ftutterNgBoardKey(boardUrl) + "res/" + target.threadId + ".htm"
    is FtutterPostTarget.Create -> "board:" + ftutterNgBoardKey(boardUrl)
}

/**
 * Each draft is read on its own: one that does not read is left out and the others kept. The whole map used to be read
 * at once, so one bad entry read as no drafts, and the next save wrote that over every draft.
 */
internal fun parseFtutterDrafts(raw: String?): Map<String, FtutterDraft> = readFtutterDrafts(raw).items.toMap()

/** The stored drafts (key and draft) and whether every one read. */
internal fun readFtutterDrafts(raw: String?): com.valoser.futacha.shared.classic.StoredListRead<Pair<String, FtutterDraft>> {
    if (raw.isNullOrBlank()) return com.valoser.futacha.shared.classic.StoredListRead.Whole(emptyList())
    val root = runCatching { draftJson.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject }.getOrNull()
        ?: return com.valoser.futacha.shared.classic.StoredListRead.Unreadable
    val decoded = root.mapNotNull { (key, value) ->
        runCatching { key to draftJson.decodeFromJsonElement(FtutterDraft.serializer(), value) }.getOrNull()
    }
    return com.valoser.futacha.shared.classic.storedListRead(root.size, decoded, decoded)
}

internal fun encodeFtutterDraftsForStore(drafts: Map<String, FtutterDraft>): String =
    draftJson.encodeToString(draftsSerializer, drafts)

/** 下書きを書き換える。空の下書きは消す。新しいものを前に。断られた時は今のまま（[ftutterDraftsUpdate]）。 */
internal fun ftutterDraftsWith(drafts: Map<String, FtutterDraft>, key: String, draft: FtutterDraft?): String =
    ftutterDraftsUpdate(drafts, key, draft).encoded

/**
 * 下書きの保存値は1つの設定（[FTUTTER_DRAFT_STORE_MAX_CHARS]字）。下書きは送っていない言葉なので、題・本文を切らず、古い下書きを
 * 押し出さない（以前は件数・長さ・全体の大きさに合わせて切ったり古いものを落としたりし、送信に失敗して閉じた
 * 時はそれを知らせなかった）。全体が上限を超える保存は丸ごと断り（[refused]、[encoded]は今のまま）、画面が伝える。
 * 消すだけ（空の下書き）なら小さくなるので、送信後の削除は必ず保存できる。
 */
internal data class FtutterDraftsUpdate(val encoded: String, val refused: Boolean)

internal fun ftutterDraftsUpdate(drafts: Map<String, FtutterDraft>, key: String, draft: FtutterDraft?): FtutterDraftsUpdate {
    val next = LinkedHashMap<String, FtutterDraft>()
    if (draft != null && !draft.isEmpty) next[key] = draft
    drafts.forEach { (k, v) -> if (k != key) next[k] = v }
    val encoded = encodeFtutterDraftsForStore(next)
    val before = encodeFtutterDraftsForStore(drafts)
    if (encoded.length > FTUTTER_DRAFT_STORE_MAX_CHARS && encoded.length > before.length) return FtutterDraftsUpdate(before, refused = true)
    return FtutterDraftsUpdate(encoded, refused = false)
}

/** 取り込んだ下書きを保存値の上限に合わせる：新しいものから丸ごと残し、入らない下書きは切らずに落として数える（取り込みが伝える）。 */
internal data class FtutterDraftsFit(val encoded: String, val dropped: Int)

internal fun ftutterBoundDrafts(drafts: Map<String, FtutterDraft>): FtutterDraftsFit {
    val kept = LinkedHashMap<String, FtutterDraft>()
    var dropped = 0
    drafts.forEach { (key, draft) ->
        val candidate = LinkedHashMap(kept).apply { put(key, draft) }
        if (encodeFtutterDraftsForStore(candidate).length <= FTUTTER_DRAFT_STORE_MAX_CHARS) kept[key] = draft else dropped++
    }
    return FtutterDraftsFit(encodeFtutterDraftsForStore(kept), dropped)
}

internal const val FTUTTER_DRAFT_STORE_MAX_CHARS = com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS

/** 下書きを残せなかった時の知らせ。残せた時は null。 */
internal fun ftutterDraftsNotice(update: FtutterDraftsUpdate): String? =
    if (update.refused) FTUTTER_DRAFT_NOT_SAVED_NOTICE else null

/** The stored drafts could not be written (the store failed): the sheet stays open. */
internal const val FTUTTER_DRAFT_WRITE_FAILED_NOTICE = "下書きを保存できませんでした"

/** What a sent post says when its draft could not be cleared: the text that comes back the next time was sent. */
internal const val FTUTTER_POSTED_DRAFT_KEPT_NOTICE = "書き込みました。下書きを消せなかったので、次に開くと送った本文が出ます"

internal const val FTUTTER_DRAFT_NOT_SAVED_NOTICE = "下書きを保存できませんでした（下書きが多すぎます）。送るか、いらない下書きを消してください"

/**
 * 開いた時のコメント：下書きのコメント、（末尾が改行でなければ改行）、引用文（原作どおり）。
 */
/**
 * The comment the sheet opens with: the draft's, and [quote] after it unless the draft holds that quote already (a sheet
 * opened again from the same post, or a failed post's text coming back, added it a second time).
 */
internal fun ftutterInitialComment(draftComment: String, quote: String?): String {
    if (quote.isNullOrEmpty()) return draftComment
    if (draftComment.isEmpty()) return quote
    if (ftutterHoldsQuote(draftComment, quote)) return draftComment
    return draftComment + (if (draftComment.endsWith("\n")) "" else "\n") + quote
}

/** Whether [comment] has every line of [quote], whole and in a row. */
internal fun ftutterHoldsQuote(comment: String, quote: String): Boolean {
    val wanted = quote.removeSuffix("\n").split("\n")
    val lines = comment.split("\n")
    if (wanted.isEmpty() || wanted.size > lines.size) return false
    return (0..lines.size - wanted.size).any { start -> wanted.indices.all { lines[start + it] == wanted[it] } }
}

/** 本文返信：全行の先頭に`>`を付ける（原作は引用行もそのまま`>>…`にする）。 */
internal fun ftutterQuoteLines(lines: List<String>): String = lines.joinToString("\n") { ">$it" } + "\n"

/** 削除キーの欄の編集の答え：残す文字と、断った時の理由（欄の下に出す）。 */
internal data class FtutterDeleteKeyEdit(val value: String, val refusal: String?)

internal const val FTUTTER_DELETE_KEY_REFUSED = "使えるのは英数字${FTUTTER_DELETE_KEY_MAX}文字までです。入力した内容は反映していません"

/**
 * 削除キーの欄の編集：英数字だけで8文字まで。使えない文字を含む編集も、8文字を超える編集も丸ごと断り、前のキーのままにして
 * 理由を返す。前は使えない文字を黙って除き、貼ったキーと違うキーを覚えた（そのキーでは消せない）。
 */
internal fun ftutterDeleteKeyEdit(previous: String, raw: String): FtutterDeleteKeyEdit {
    val usable = raw.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
    val value = if (usable) fieldEdit(previous, raw, FTUTTER_DELETE_KEY_MAX) else previous
    return FtutterDeleteKeyEdit(value, if (value == raw) null else FTUTTER_DELETE_KEY_REFUSED)
}

/** 初回に作る削除キー：英数字から「W」を除いた61種で8文字（原作）。 */
internal fun ftutterGenerateDeleteKey(random: Random = Random.Default): String {
    val alphabet = (('0'..'9') + ('a'..'z') + ('A'..'Z')).filter { it != 'W' }
    return (1..8).map { alphabet[random.nextInt(alphabet.size)] }.joinToString("")
}

/** 送る内容。 */
internal data class FtutterPostInput(val draft: FtutterDraft, val image: com.valoser.futacha.shared.util.SanitizedAttachment?, val deleteKey: String)

/**
 * 書き込み画面に出す理由（監査M6）。添付の誤りと、送信の検査・失敗の理由を別々に出す（以前は添付の誤りが1つあると、
 * 削除キーが空・本文が空・送信の失敗の理由が隠れ、押しても何も起きないように見えた）。
 */
internal fun ftutterPostErrors(vararg errors: String?): List<String> =
    errors.filterNotNull().filter { it.isNotBlank() }.distinct()

internal fun ftutterSourceAttachmentNotice(fileName: String, canAttach: Boolean): String =
    if (canAttach) "取り込み元の添付: $fileName\nファイル本体はバックアップに含まれません。添付ボタンから選び直してください。"
    else "取り込み元の添付: $fileName\nこの板の返信には画像を添付できないため、取り込み元の添付は使われません。"

/**
 * 「あぷ小」を出すか：アップロードの口があれば、板・返信かどうかに関わらず出す。あぷ小は本文にファイル名を書くだけなので、
 * 添付欄の無いimgの返信でも使える（他の3モードは2026-11-11に対応済み。ふたったー風だけ添付の条件で隠していた）。
 */
internal fun ftutterPostOffersUps(uploadAvailable: Boolean): Boolean = uploadAvailable

/** 書き込む・閉じるを押せるか（監査M7：「あぷ小」のアップロード中は、ファイル名が本文に入る前に送る・閉じて放置するのを防ぐ）。 */
/**
 * Whether 「書き込む」 may send: not while a send is out, the attachment holds the send (a change under way or its question
 * unanswered, FutaberAttachment.holdsTheSend), an upload runs, or once this sheet's post went out ([sent]): the button
 * came back while the sent draft was being cleared, and the same post could be sent twice. Nor while the sheet is
 * [closing] (its draft being kept before it goes): the close then took the sheet, and the send, away.
 */
internal fun ftutterPostCanSend(sending: Boolean, attachmentProcessing: Boolean, uploading: Boolean, sent: Boolean, closing: Boolean): Boolean =
    !sending && !attachmentProcessing && !uploading && !sent && !closing

/** All that a press of 送信 sends: the same press again only when every part of it is the same. */
internal data class FtutterUnkeptPost(val post: FtutterPostInput, val aimogePictures: List<com.valoser.futacha.shared.util.SanitizedAttachment>)

/** What a send says when its text could not be kept as a draft first: pressed again, it goes without. */
internal const val FTUTTER_SEND_UNKEPT_DRAFT_MESSAGE =
    "下書きを残せませんでした。このまま送ると、送信中にアプリが終わった時に本文が残りません。もう一度押すと送ります"

internal fun ftutterPostCanClose(sending: Boolean, uploading: Boolean): Boolean = !sending && !uploading

/** 打ち終わってから下書きを残すまでの間（監査M5。ふたばー風の下書きと同じ）。 */
internal const val FTUTTER_DRAFT_AUTOSAVE_DELAY_MS = 400L

/**
 * 書き込みのダイアログ（原作 KakikomiDialog）。スレッドが後ろに見える。閉じる時に下書きを保存し、送信に成功すると消す。
 * 打っている間も[FTUTTER_DRAFT_AUTOSAVE_DELAY_MS]ごとに残す（監査M5：原作は閉じる時だけで、閉じずに画面から外れる・アプリが
 * 終わると長文が消えた）。
 * 原作の下付きのシート（T-B3）。送信に失敗した時は、原作のようにシートを閉じてサーバーの本文をトーストで出し、本文は下書きに残す。
 */
@Composable
internal fun FtutterPostDialog(
    target: FtutterPostTarget,
    boardUrl: String,
    boardName: String,
    initialDraft: FtutterDraft,
    quote: String?,
    deleteKey: String,
    confirmBeforePost: Boolean,
    capabilities: BoardPostingCapabilities,
    pickerPreference: AttachmentPickerPreference,
    preferredFileManagerPackage: String?,
    deviceInfo: () -> String,
    uploadUps: (suspend (com.valoser.futacha.shared.util.SanitizedAttachment, String) -> Result<String>)?,
    onDeleteKeyChange: (String) -> Unit,
    /**
     * 下書きを残し、残せたかを答える。[announce]が真の時（閉じた時）だけ、残せなかった知らせを出す。シートは残せた時だけ
     * 「残した」として閉じる。
     */
    onSaveDraft: FtutterDraftSaver,
    onSend: suspend (FtutterPostInput) -> Result<String?>,
    onSent: (String?) -> Unit,
    /** The post went out but its draft could not be cleared: the text that comes back the next time was sent. */
    onSentDraftKept: () -> Unit = {},
    onDismiss: () -> Unit,
    handwritingEnabled: Boolean = false,
    /** 手書きのコピーを保存する。失敗した時はその文を返し、書き込み画面の中に出す（L22）。 */
    onHandwritingSaved: suspend (ImageData) -> String? = { null },
    /** 書いている手書きを残す場所。アプリと一緒に消えた手書きを、次に開いた時に復元できる（L69）。null なら残さない。 */
    drawingRecoveryFileSystem: com.valoser.futacha.shared.util.FileSystem? = null,
    /**
     * シートの時の失敗：シートを閉じてトーストを出す。送った本文[draft]と添付[image]を組で返し、次に開いた時に組のまま戻す
     * （下書きの保存が断られていても、送った本文と画像が食い違わない）。
     */
    onFailed: (toast: FtutterPostToast, draft: FtutterDraft, image: com.valoser.futacha.shared.util.SanitizedAttachment?) -> Unit = { _, _, _ -> },
    /** 前に失敗した時の添付（シートの時だけ）。 */
    initialImage: com.valoser.futacha.shared.util.SanitizedAttachment? = null
) {
    val colors = LocalFtutterColors.current
    val scope = rememberCoroutineScope()
    val isReply = target is FtutterPostTarget.Reply
    // img/b では題名・名前の欄が無く、img/b の返信には添付が無い（原作。公式のフォームと同じ）。
    val imgB = ftutterIsImgB(boardUrl)
    var title by remember { mutableStateOf(initialDraft.title) }
    var name by remember { mutableStateOf(initialDraft.name) }
    var mail by remember { mutableStateOf(initialDraft.mail) }
    var comment by remember { mutableStateOf(ftutterInitialComment(initialDraft.comment, quote)) }
    var sourceAttachmentPath by remember { mutableStateOf(initialDraft.sourceAttachmentPath) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmOpen by remember { mutableStateOf(false) }
    /** What the person confirmed: a picture that came back since does not go with the confirmation. */
    var confirmedAs by remember { mutableStateOf<com.valoser.futacha.shared.ui.picker.PostFormConfirmation?>(null) }
    var clearOpen by remember { mutableStateOf(false) }
    var closeConfirmOpen by remember { mutableStateOf(false) }
    var deleteKeyOpen by remember { mutableStateOf(false) }
    var drawingOpen by remember { mutableStateOf(false) }
    var handwritingError by remember { mutableStateOf<String?>(null) }
    // この画面で変えた削除キーは、保存が届く前でもすぐ使う（監査L11：変えてすぐ送ると古いキーで送っていた）。
    var deleteKeyNow by remember(deleteKey) { mutableStateOf(deleteKey) }
    var upsBusy by remember { mutableStateOf(false) }
    // Links, notifications and the watch wait while a post goes out, as in the other modes.
    com.valoser.futacha.shared.ui.ReportPostingInFlight(sending || upsBusy)
    // Every entry asks for its change as the person acts and commits only while it is the newest (PostFormWork): a slower
    // earlier video, picture, paste or several-picture pick never takes a newer choice's place.
    val attachment = remember {
        FutaberAttachment(scope, com.valoser.futacha.shared.ui.picker.PostFormWork("ftutter:$boardUrl:$target") { "$boardUrl:$target" }).also { it.restore(initialImage) }
    }
    val work = attachment.work
    // 送信に成功した後は、遅れて動く自動保存が送った本文を下書きへ戻さない。
    var sent by remember { mutableStateOf(false) }
    fun draft() = FtutterDraft(title, name, mail, comment, sourceAttachmentPath)
    LaunchedEffect(attachment.image) { if (attachment.image != null) sourceAttachmentPath = "" }
    // Closing waits for the draft to be kept: a refused or failed save does not close as if the text were kept (it said
    // so and closed, and the text was gone). The person then chooses to go back to it or to drop it.
    var closing by remember { mutableStateOf(false) }
    var unsavedCloseOpen by remember { mutableStateOf(false) }
    fun dismissNow() {
        attachment.clear()
        onDismiss()
    }
    /**
     * Keeps the draft, then closes. Typing goes on while it waits: the sheet closes only once what was kept is what it
     * shows (it closed on the text taken before, and the words typed meanwhile were gone).
     */
    fun saveAndClose() {
        if (!ftutterPostCanClose(sending, upsBusy) || closing) return
        closing = true
        scope.launch {
            try {
                while (true) {
                    val taken = draft()
                    when (onSaveDraft.save(taken, true)) {
                        FtutterDraftSave.Saved -> if (draft() == taken) { dismissNow(); return@launch }
                        // (Newer is a clear's answer only.)
                        FtutterDraftSave.Refused, FtutterDraftSave.Failed, FtutterDraftSave.Newer -> { unsavedCloseOpen = true; return@launch }
                    }
                }
            } finally {
                closing = false
            }
        }
    }
    fun close() {
        if (!ftutterPostCanClose(sending, upsBusy) || closing) return
        // 下書きにファイル本体は残らない。戻る・枠外・閉じるのどこからでも、失う前に確認する（監査M32）。
        // 選んだ直後の処理中や、圧縮の返答待ちのファイルも対象にする。
        if (attachment.image != null || attachment.processing || attachment.pendingCompression != null) {
            closeConfirmOpen = true
        } else {
            saveAndClose()
        }
    }
    // The draft is kept while typing, a send under way included (the app ending while it waits for the server kept
    // neither the result nor the last words). What counts as kept moves only once a write went through: a refused one
    // is tried again on the next change, also when the text comes back to what it was.
    val currentSaveDraft by androidx.compose.runtime.rememberUpdatedState(onSaveDraft)
    LaunchedEffect(Unit) {
        // What the store held at the opening counts as kept: shown unchanged, it is not written back over a draft stored
        // since. Anything else the sheet opened with (a quote added, a failed post's text) differs and is kept.
        val autosave = FtutterDraftAutosave(currentSaveDraft.storedAtOpen) { draft, announce -> currentSaveDraft.save(draft, announce) }
        snapshotFlow { draft() }.collectLatest { current ->
            if (autosave.isKept(current)) return@collectLatest
            delay(FTUTTER_DRAFT_AUTOSAVE_DELAY_MS)
            if (sent) return@collectLatest
            autosave.keep(current)
        }
    }
    // シートの時は jpg・jpeg・png・gif・webp・mp4・webm に絞る（M89）。原作はファイルの選択だったが、画像の一覧が出なくて
    // 困るという声（may 1448778226）でユーザーが変更を認め、画像はギャラリー、動画は別の項目で選ぶ。
    val onPicked: suspend (com.valoser.futacha.shared.util.ImageData, AttachmentRequest) -> Unit = { picked, request ->
        if (!ftutterAttachmentExtensionAllowed(picked.fileName)) { if (work.isLatest(request)) attachment.error = FTUTTER_ATTACHMENT_EXTENSION_REFUSED }
        else { val _ = attachment.take(picked, capabilities, isReply, request) }
    }
    // 優先ファイルマネージャーは渡さない：渡すとそのファイラーが開き、画像の一覧が出ない声が直らない。
    val pickVideo = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        preference = AttachmentPickerPreference.MEDIA,
        mimeType = FTUTTER_ATTACHMENT_VIDEO_TYPES,
        maxBytes = com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES,
        preferredFileManagerPackage = null,
        onSelectionError = { attachment.error = it },
        onImageSelected = onPicked
    )
    val pick = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        preference = AttachmentPickerPreference.MEDIA,
        mimeType = FTUTTER_ATTACHMENT_IMAGE_TYPES,
        maxBytes = com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES,
        preferredFileManagerPackage = null,
        onSelectionError = { attachment.error = it },
        onImageSelected = onPicked
    )
    // こちらの追加：コピーした画像を添付する（may 1447450917）。添付の決まりは選んだファイルと同じ。
    val pasteImage = com.valoser.futacha.shared.ui.picker.rememberPostClipboardPaste(
        work = work,
        onImage = { picked, request -> val _ = attachment.take(picked, capabilities, isReply, request) },
        onError = { attachment.error = it }
    )
    // あぷ小 is a change of its own: its read and upload count as work (the send waits from the moment the file comes
    // back, not only once it was read), and a clear since keeps the body empty.
    val pickUps = com.valoser.futacha.shared.ui.board.rememberPostAttachmentPickerLauncher(
        work = work,
        piece = com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD,
        preference = pickerPreference,
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = { error = it },
        // Within the pick's own read: picking again cancels this one, and its busy mark ends with it (an older upload's
        // end no longer cleared the mark of the newer one still under way).
        onImageSelected = { original, request ->
            val upload = uploadUps ?: return@rememberPostAttachmentPickerLauncher
            upsBusy = true
            try {
                // S-1: the location is removed as from the attachment (always in this mode); never uploaded as picked.
                val prepared = when (val pick = com.valoser.futacha.shared.ui.toshiaki.prepareCompatUpsPick(
                    original, com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP
                )) {
                    com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.StripFailed -> {
                        error = "画像の位置情報を削除できませんでした"
                        return@rememberPostAttachmentPickerLauncher
                    }
                    com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.TooLarge -> {
                        error = "サイズが大きすぎます！"
                        return@rememberPostAttachmentPickerLauncher
                    }
                    is com.valoser.futacha.shared.ui.toshiaki.ToshiakiUpsPick.Ready -> pick.prepared
                }
                val picked = prepared.image
                // A newer あぷ小 pick replaced this one before it went: nothing is sent.
                if (!work.isLatest(request)) return@rememberPostAttachmentPickerLauncher
                upload(picked, deleteKeyNow)
                    .onSuccess { file ->
                        if (!work.commitNow(request) { comment = com.valoser.futacha.shared.ui.toshiaki.appendCompatPostText(comment, file) }) {
                            error = "$file をあぷ小へ上げましたが、入力をクリアしたので本文には足していません"
                        }
                    }
                    .onFailure { error = it.message ?: "アップロードできませんでした" }
            } finally {
                upsBusy = false
            }
        }
    )
    val isAimogeBoard = remember(boardUrl) { com.valoser.futacha.shared.site.boardSiteOf(boardUrl) == com.valoser.futacha.shared.site.BoardSite.AIMOGE }
    androidx.compose.runtime.SideEffect { attachment.aimogeBoard = isAimogeBoard }
    val aimogeExtrasOwner = com.valoser.futacha.shared.ui.toshiaki.rememberAimogeExtrasOwner(
        attachment.image, target, boardUrl,
        kept = null // this mode's drafts keep the text only: the first picture does not come back either
    ) { error = it }
    val pickMany = com.valoser.futacha.shared.ui.board.rememberMultipleImagePickerLauncher(
        maxCount = com.valoser.futacha.shared.ui.toshiaki.toshiakiMultiPickMax(isAimogeBoard),
        maxBytes = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_UPS_PICKER_MAX_BYTES,
        work = work,
        restGoWithTheFirst = isAimogeBoard,
        firstIsTheAttachment = { attachment.image == null && !(imgB && isReply) },
        onSelectionError = { error = it },
        // Runs as the pick's change, asked for as the picker opened: what the sheet had then decides where they go. A
        // pick that comes back while a post is on its way is not used: its uploads would race the post, and their names
        // could not go into the body any more.
        onImagesSelected = { picked, notice, request ->
            if (!upsBusy && !sending) {
                upsBusy = true
                @Suppress("TooGenericExceptionCaught") // any failure becomes the message; a cancellation is rethrown
                try {
                    error = com.valoser.futacha.shared.ui.toshiaki.applyCompatPickedPictures(
                        picked, attachment.image, !(imgB && isReply), isAimogeBoard, boardUrl,
                        setAttachment = { image -> attachment.take(image, capabilities, isReply, request) },
                        upload = uploadUps?.takeUnless { request.fromEndedProcess }?.let { up -> { image -> up(image, deleteKeyNow).getOrThrow() } },
                        appendName = { name -> work.commitNow(request) { comment = com.valoser.futacha.shared.ui.toshiaki.appendCompatPostText(comment, name) } },
                        isLatest = { work.isLatest(request) && !sending },
                        owner = aimogeExtrasOwner,
                        prepareExtra = attachment::prepareExtra,
                        // S-1: the pictures going to あぷ小 lose their location as the attachment does.
                        prepareUpload = com.valoser.futacha.shared.ui.futaber.FUTABER_UPS_STRIP,
                        notice = notice
                    ).ifEmpty { null }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // As the other modes do: a picked picture's temporary file that cannot be read (a cache cleared
                    // under it) is a message, not a crash (audit 2026-12-08 G11).
                    error = e.message ?: "画像を使えませんでした"
                } finally {
                    upsBusy = false
                }
            } else {
                if (sending) error = "書き込み中に選んだ画像は使いません"
                withContext(kotlinx.coroutines.Dispatchers.IO) { picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard) }
            }
        }
    )
    fun validateForSend(): Boolean {
        com.valoser.futacha.shared.ui.board.thread.validateThreadReplyForm(deleteKeyNow, comment)?.let {
            error = it
            return false
        }
        return true
    }
    /**
     * The post told to be sent although its text could not be kept as a draft first: pressed again, that very post goes
     * (its text, its picture and the あいもげ pictures with it). Anything else is a post not told of yet.
     */
    var sendUnkept by remember { mutableStateOf<FtutterUnkeptPost?>(null) }
    /**
     * Sends what the sheet shows when pressed, once. The post is taken whole now (text and picture): the result, the
     * failure record and the draft all use that one post. The sheet stays sending until the result is recorded (the
     * draft cleared, or the failure kept and the sheet closed): it came back while those waited, and a second send or an
     * edit then went with, or was recorded from, another moment.
     */
    fun send() {
        if (!ftutterPostCanSend(sending, attachment.holdsTheSend || pasteImage.busy, upsBusy, sent, closing) || !validateForSend()) return
        // 拒否された添付の誤りは、添付が付いていないので送信には関わらない。押したら消して、今回の理由を見せる。
        attachment.clearError()
        sending = true
        error = null
        val posted = FtutterPostInput(draft(), attachment.image, deleteKeyNow)
        // F-1/Z-1: the あいもげ 2nd and 3rd pictures go with this post as the sheet shows them now.
        val aimogeExtras = com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras.captureForPost(boardUrl, attachment.image)
        val whole = FtutterUnkeptPost(posted, aimogeExtras.pictures)
        scope.launchAlwaysCleaning(cleanUp = { sending = false }) {
            // The text goes into the draft before the post goes out: the app may end while it waits for the server. One
            // that cannot be kept is told here, and the post goes only when pressed again for the same post.
            when (onSaveDraft.save(posted.draft, false)) {
                FtutterDraftSave.Saved -> Unit
                FtutterDraftSave.Refused, FtutterDraftSave.Failed, FtutterDraftSave.Newer -> if (sendUnkept != whole) {
                    sendUnkept = whole
                    error = FTUTTER_SEND_UNKEPT_DRAFT_MESSAGE
                    return@launchAlwaysCleaning
                }
            }
            val result = try {
                com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(aimogeExtras) { onSend(posted) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Result.failure(failure)
            }
            result.onSuccess { id ->
                // A post that went out keeps the sheet from sending again, also once the clear below ends.
                sent = true
                val cleared = onSaveDraft.clearSent(posted.draft)
                onSent(id)
                // Told after the post's own notice: the draft that comes back the next time was sent.
                when (cleared) {
                    FtutterDraftSave.Refused, FtutterDraftSave.Failed -> onSentDraftKept()
                    // Cleared, or a draft written since stays: the sent text is not in the draft either way.
                    FtutterDraftSave.Saved, FtutterDraftSave.Newer -> Unit
                }
            }.onFailure { failure ->
                // 原作：シートを閉じてサーバーの本文をトーストで出す。本文は下書きに残す（H11・M18）。シートを閉じるので、
                // 残せなかった時は手で閉じた時と同じく伝える。
                // The failed post keeps its own text with its picture (onFailed), whatever the save comes to.
                val _ = onSaveDraft.save(posted.draft, true)
                onFailed(ftutterPostFailureToast(failure), posted.draft, posted.image)
            }
        }
    }
    var menu by remember { mutableStateOf(false) }
    // 添付の画像を大きく見る（may 1447418590：選んだ画像を書き込み画面で確かめられなかった）。
    var previewOpen by remember { mutableStateOf(false) }
    val previewImage = attachment.image?.takeIf { previewOpen && ftutterAttachmentIsPicture(it.fileName) }
    if (previewOpen && previewImage == null) previewOpen = false
    previewImage?.let { image ->
        com.valoser.futacha.shared.ui.board.ZoomableAttachmentPreviewDialog(image.bytes, "添付画像プレビュー") { previewOpen = false }
    }
    // ︙の中身。原作：クリア／削除キー（値を見せる）／端末情報（文を見せる）／アップロードキャッシュのクリア（M46）。
    // こちらの「手書き」（拡張）は「その他の機能」へ（T-B1）。
    val menuOriginals: @Composable () -> Unit = {
        DropdownMenuItem(text = { Text("クリア") }, onClick = { menu = false; clearOpen = true },
            modifier = Modifier.testTag("ftutter-post-clear"))
        DropdownMenuItem(
            text = { FtutterMenuTwoLines("削除キー", deleteKeyNow) },
            onClick = { menu = false; deleteKeyOpen = true }, modifier = Modifier.testTag("ftutter-post-delete-key"))
        val info = deviceInfo()
        DropdownMenuItem(
            text = { FtutterMenuTwoLines("端末情報", info) },
            onClick = {
                menu = false
                // 原作は今の本文の後ろへそのまま足す（M47）。
                comment += info
            }, modifier = Modifier.testTag("ftutter-post-device-info"))
        DropdownMenuItem(
            text = { Text("アップロードキャッシュのクリア") },
            enabled = !sending,
            onClick = {
                menu = false
                // 選んで取り込んだファイルを手放す（こちらは選んだファイルをメモリに持つだけで、キャッシュはこれだけ）。
                attachment.clear()
                handwritingError = null
            },
            modifier = Modifier.testTag("ftutter-post-clear-upload-cache")
        )
    }
    val multiPick: (() -> Unit)? = pickMany?.takeIf { uploadUps != null || isAimogeBoard }
        ?.let { many -> { if (ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing)) many() } }
    // 送信中は選ばない（複数選択と同じ守り）。
    val pickOne: () -> Unit = { if (ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing)) pick() }
    val pickOneVideo: () -> Unit = { if (ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing)) pickVideo() }
    val menuHandwriting: @Composable () -> Unit = {
        // こちらの追加：複数の画像を一度に選ぶ（1枚目は添付、残りはあぷ小。あいもげは3枚まで1つの書き込みに）。
        if (pickMany != null && (uploadUps != null || isAimogeBoard)) DropdownMenuItem(
            text = { Text(com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_MULTI_PICK_LABEL) },
            enabled = ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing),
            onClick = { menu = false; pickMany() },
            modifier = Modifier.testTag("ftutter-post-multi")
        )
        DropdownMenuItem(
            text = { Text("画像を貼り付け") },
            enabled = ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing) && !pasteImage.busy,
            onClick = { menu = false; pasteImage.paste() },
            modifier = Modifier.testTag("ftutter-post-paste-image")
        )
        if (handwritingEnabled) DropdownMenuItem(
            text = { Text("手書き") },
            enabled = ftutterPostCanSend(sending, attachment.processing, upsBusy, sent, closing),
            onClick = { menu = false; drawingOpen = true },
            modifier = Modifier.testTag("ftutter-post-handwriting")
        )
    }
    val menuButton: @Composable () -> Unit = {
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("ftutter-post-menu")) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "メニュー", tint = colors.text)
            }
            FtutterFoldedMenu(
                expanded = menu, onDismiss = { menu = false }, tag = "ftutter-post-menu", hasExtras = true,
                original = { menuOriginals() }, extras = { menuHandwriting() }
            )
        }
    }
    val onSendTap: () -> Unit = {
        if (validateForSend()) {
            if (confirmBeforePost) { confirmedAs = work.confirmation(); confirmOpen = true } else send()
        }
    }
    FtutterPostSheet(
        sending = sending,
        onDismiss = { close() },
        fields = { focus ->
            if (!imgB) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.valoser.futacha.shared.ui.board.ImeOutlinedTextField(title, { title = it }, label = { Text("題名") }, singleLine = true,
                        modifier = Modifier.weight(1f).testTag("ftutter-post-title"))
                    com.valoser.futacha.shared.ui.board.ImeOutlinedTextField(name, { name = it }, label = { Text("おなまえ") }, singleLine = true,
                        modifier = Modifier.weight(1f).testTag("ftutter-post-name"))
                }
            }
            com.valoser.futacha.shared.ui.board.ImeOutlinedTextField(mail, { mail = it }, label = { Text("E-mail") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("ftutter-post-mail"))
            com.valoser.futacha.shared.ui.board.ImeOutlinedTextField(comment, { comment = it }, label = { Text("コメント") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).focusRequester(focus).testTag("ftutter-post-comment"))
            if (!(imgB && isReply) || attachment.image?.isHandwriting == true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!(imgB && isReply)) FtutterAttachButton(pickOne, pickOneVideo, multiPick, Icons.Rounded.AddPhotoAlternate, "画像を足す", colors.text)
                    FtutterAttachmentThumbnail(attachment.image) { previewOpen = true }
                    val shown = attachment.image?.fileName ?: if (attachment.processing) "準備中…" else null
                    if (shown != null) Text(shown, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                    if (attachment.image != null) {
                        IconButton(onClick = { attachment.clear(); handwritingError = null }, modifier = Modifier.testTag("ftutter-post-detach")) {
                            Icon(Icons.Rounded.Close, contentDescription = "添付を外す", tint = colors.text)
                        }
                    }
                }
            }
            if (sourceAttachmentPath.isNotEmpty()) {
                val canAttach = !(imgB && isReply)
                Text(ftutterSourceAttachmentNotice(sourceAttachmentPath.substringAfterLast('/'), canAttach),
                    color = colors.text, fontSize = 12.sp, modifier = Modifier.testTag("ftutter-draft-attachment-reselect"))
                if (!canAttach) TextButton(onClick = { sourceAttachmentPath = "" },
                    modifier = Modifier.testTag("ftutter-draft-attachment-dismiss")) { Text("案内を消す") }
            }
            if (!(imgB && isReply)) {
                com.valoser.futacha.shared.ui.board.IncomingSharedAttachmentButton(enabled = !sending) {
                    attachment.offer(it, capabilities, isReply, attachment.work.ask())
                }
            }
            ftutterPostErrors(attachment.error, handwritingError, error).forEach {
                Text(it, color = FTUTTER_ALERT_COLOR, fontSize = 12.sp, modifier = Modifier.testTag("ftutter-post-error"))
            }
            if (attachment.processing || upsBusy) Text(
                if (upsBusy) "アップロードが終わると書き込めます" else "添付ファイルの準備が終わると書き込めます",
                color = colors.text, fontSize = 12.sp, modifier = Modifier.testTag("ftutter-post-busy-reason"))
            attachment.pendingCompression?.let { pending ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("容量を超えています。圧縮しますか？", color = colors.text, modifier = Modifier.weight(1f))
                    TextButton(onClick = { attachment.compress(pending, capabilities) }) { Text("圧縮") }
                    TextButton(onClick = { attachment.cancelCompression() }) { Text("やめる") }
                }
            }
            attachment.pendingUps?.let { (_, question) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(question, color = colors.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = !upsBusy, modifier = Modifier.testTag("ftutter-video-ups-ok"), onClick = {
                        // Only the video the newest pick asked about goes up.
                        val video = attachment.takeUpsAnswer() ?: return@TextButton
                        val request = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                        val job = work.start(scope, request) {
                            // S-2: the video goes up without its location boxes, as the attachment does.
                            val sentVideo = com.valoser.futacha.shared.util.SanitizedAttachment.video(video).getOrElse {
                                error = "画像の位置情報を削除できませんでした"
                                return@start
                            }
                            error = com.valoser.futacha.shared.ui.toshiaki.uploadCompatVideoToUps(sentVideo,
                                uploadUps?.let { up -> { v -> up(v, deleteKeyNow).getOrThrow() } },
                                appendName = { name ->
                                    work.commitNow(request) { comment = com.valoser.futacha.shared.ui.toshiaki.appendCompatPostText(comment, name) }
                                })
                        }
                        if (job != null) {
                            upsBusy = true
                            job.invokeOnCompletion { upsBusy = false }
                        }
                    }) { Text("OK") }
                    TextButton(onClick = { attachment.clearPendingUps() }) { Text("やめる") }
                }
            }
            if (deleteKeyNow.isBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("投稿には削除キーの設定が必要です", color = colors.text, fontSize = 12.sp,
                        modifier = Modifier.weight(1f).testTag("ftutter-post-key-required"))
                    TextButton(onClick = { deleteKeyOpen = true }, enabled = !sending,
                        modifier = Modifier.testTag("ftutter-post-set-delete-key")) { Text("削除キーを設定") }
                }
            }
        },
        bar = {
            menuButton()
            // あぷ小はファイル名を本文に書くだけなので、添付できないimgの返信でも出す（あいもげスレ01a1e1d7の報告）。
            if (ftutterPostOffersUps(uploadUps != null)) {
                TextButton(onClick = pickUps, enabled = !upsBusy, modifier = Modifier.testTag("ftutter-post-ups")) {
                    Icon(Icons.Rounded.DriveFolderUpload, contentDescription = null, tint = colors.text)
                    Spacer(Modifier.width(8.dp))
                    Text(if (upsBusy) "アップロード中…" else "あぷ小", color = colors.text)
                }
            }
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.Button(
                onClick = onSendTap,
                enabled = ftutterPostCanSend(sending, attachment.holdsTheSend, upsBusy, sent, closing),
                modifier = Modifier.testTag("ftutter-post-send")
            ) { Text("書き込む") }
        }
    )
    if (drawingOpen) FutachaAppLockAwareWindow {
        Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            // The shared drawing toolbar uses white labels, including in light themes.
            val palette = ftutterMediaPalette(colors).let {
                if (it.chrome.luminance() <= 0.1833f) it else it.copy(chrome = Color(0xFF800000))
            }
            CompositionLocalProvider(com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette provides palette) {
                Surface(Modifier.fillMaxSize()) {
                    com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostDrawingScreen(
                        onSaved = { image ->
                            val saved = attachment.takeDrawing(image, capabilities, isReply)
                            if (saved is com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.NotAttached) return@ToshiakiPostDrawingScreen saved
                            drawingOpen = false
                            handwritingError = null
                            // The copy's result comes later; the drawing screen does not wait for it (L39).
                            scope.launch { onHandwritingSaved(image)?.let { handwritingError = it } }
                            saved
                        },
                        onBack = { drawingOpen = false },
                        // 参照ヘルプの「手書き」の節だけを出す（L70。としあき(仮)のヘルプ全体を開いていた）。
                        helpSectionId = com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DRAWING_HELP_SECTION,
                        recoveryFileSystem = drawingRecoveryFileSystem
                    )
                }
            }
        }
    }
    if (confirmOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { confirmOpen = false },
            title = { Text("この内容で書き込みますか？") },
            confirmButton = { TextButton(onClick = {
                confirmOpen = false
                val asConfirmed = confirmedAs
                if (asConfirmed != null && work.isAsConfirmed(asConfirmed)) send()
                else error = com.valoser.futacha.shared.ui.picker.POST_FORM_CHANGED_SINCE_CONFIRMATION
            }, modifier = Modifier.testTag("ftutter-post-confirm")) { Text("OK") } },
            dismissButton = { TextButton(onClick = { confirmOpen = false }) { Text("キャンセル") } }
        ) }
    }
    if (unsavedCloseOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { unsavedCloseOpen = false },
            title = { Text("下書きを保存できませんでした") },
            text = { Text("閉じると、書いた内容は残りません。") },
            confirmButton = {
                TextButton(onClick = { unsavedCloseOpen = false; dismissNow() },
                    modifier = Modifier.testTag("ftutter-post-close-unsaved")) { Text("破棄して閉じる") }
            },
            dismissButton = { TextButton(onClick = { unsavedCloseOpen = false }) { Text("書き込みに戻る") } }
        ) }
    }
    if (closeConfirmOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { closeConfirmOpen = false },
            title = { Text("添付ファイルを破棄して閉じますか？") },
            text = { Text("添付ファイルは下書きに残りません。文字の下書きは保存します。") },
            confirmButton = {
                TextButton(onClick = {
                    closeConfirmOpen = false
                    saveAndClose()
                }) { Text("破棄して閉じる") }
            },
            dismissButton = { TextButton(onClick = { closeConfirmOpen = false }) { Text("キャンセル") } }
        ) }
    }
    if (clearOpen) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { clearOpen = false },
            title = { Text("書き込み内容をクリアしますか？") },
            confirmButton = {
                TextButton(onClick = {
                    clearOpen = false
                    title = ""; name = ""; mail = ""; comment = ""; sourceAttachmentPath = ""
                    // The clear is the newest change of the body too: an あぷ小 upload under way adds no name to it.
                    val _ = work.ask(com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD)
                    attachment.clear()
                }, modifier = Modifier.testTag("ftutter-post-clear-ok")) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { clearOpen = false }) { Text("キャンセル") } }
        ) }
    }
    if (deleteKeyOpen) {
        FtutterDeleteKeyDialog(deleteKeyNow, onDismiss = { deleteKeyOpen = false }) { key ->
            deleteKeyOpen = false
            deleteKeyNow = key
            error = null
            onDeleteKeyChange(key)
        }
    }
}

/**
 * 削除キーの入力（英数字だけ、8文字まで。空は断る）。原作の形（M48）：右上に「自動生成」、値は伏せずに見せ、
 * 下に「N/8」（読み上げは「残り N 文字（半角相当）」）。
 */
@Composable
internal fun FtutterDeleteKeyDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf<String?>(null) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        properties = ftutterInputDialogProperties(),
        modifier = Modifier.imePadding().testTag("ftutter-delete-key-dialog"),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { value = ftutterGenerateDeleteKey(); error = null },
                        modifier = Modifier.testTag("ftutter-delete-key-generate")) { Text("自動生成") }
                }
                // 英数字のパスワード用キーボード（監査L10：日本語のキーボードの変換中の文字を捨てて文字が重なり、学習辞書にも残った）。
                OutlinedTextField(value, { edited -> ftutterDeleteKeyEdit(value, edited).let { value = it.value; error = it.refusal } }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default.copy(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("ftutter-delete-key"))
                val remaining = ftutterDeleteKeyRemainingLabel(value)
                Text("${value.length}/$FTUTTER_DELETE_KEY_MAX", fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = remaining }.testTag("ftutter-delete-key-count"),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (value.isEmpty()) error = "削除キーが空です！" else onSave(value) }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/**
 * 記事削除（原作 DeleteResuDialog）：見出しの無い小さな箱に、削除キー（伏せずに下線の欄、初期値は保存の削除キー）と
 * 「画像だけ」、塗りの「記事削除」だけ（M39）。キャンセルの釦は無く、外を押すか戻るで閉じる。
 */
@Composable
internal fun FtutterDeletePostDialog(deleteKey: String, onDismiss: () -> Unit, onDelete: (key: String, imageOnly: Boolean) -> Unit) {
    var key by remember { mutableStateOf(deleteKey) }
    var keyRefusal by remember { mutableStateOf<String?>(null) }
    var imageOnly by remember { mutableStateOf(false) }
    val colors = LocalFtutterColors.current
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popUp,
        modifier = Modifier.testTag("ftutter-delete-post-dialog"),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                androidx.compose.material3.TextField(
                    key, { edited -> ftutterDeleteKeyEdit(key, edited).let { key = it.value; keyRefusal = it.refusal } }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default.copy(keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii),
                    colors = androidx.compose.material3.TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedTextColor = colors.text, unfocusedTextColor = colors.text
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("ftutter-delete-post-key")
                )
                keyRefusal?.let { Text(it, color = colors.text, fontSize = 12.sp, modifier = Modifier.testTag("ftutter-delete-post-key-refused")) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Row(Modifier.weight(1f).clickable { imageOnly = !imageOnly }, verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = imageOnly, onCheckedChange = { imageOnly = it })
                        Spacer(Modifier.width(4.dp))
                        Text("画像だけ", color = colors.text)
                    }
                    androidx.compose.material3.Button(
                        onClick = { onDelete(key, imageOnly) }, enabled = key.isNotEmpty(),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = colors.midoku, contentColor = colors.onMidoku),
                        modifier = Modifier.testTag("ftutter-delete-post-send")
                    ) { Text("記事削除") }
                }
            }
        },
        confirmButton = {}
    ) }
}

/** What to write so this mode and the shared delete key (AppState's last used one) become one key (D-B6, J6). */
internal data class FtutterDeleteKeySync(val own: String? = null, val shared: String? = null)

/**
 * The delete key is one for all four modes. [lastSynced] is the value both sides last agreed on in this run (null at the
 * start): the shared one wins at the start, so the key the other modes use stays; later, whichever side moved wins.
 */
internal fun ftutterDeleteKeySync(own: String?, shared: String, lastSynced: String?, generate: () -> String): FtutterDeleteKeySync {
    val mine = own?.takeIf { it.isNotBlank() }
    val common = shared.takeIf { it.isNotBlank() }
    return when {
        mine == null && common == null -> generate().let { FtutterDeleteKeySync(it, it) }
        mine == null -> FtutterDeleteKeySync(own = common)
        common == null -> FtutterDeleteKeySync(shared = mine)
        mine == common -> FtutterDeleteKeySync()
        lastSynced == null || mine == lastSynced -> FtutterDeleteKeySync(own = common)
        else -> FtutterDeleteKeySync(shared = mine)
    }
}


/** 添付が静止画・GIF（サムネイルとプレビューを出す）。動画は名前だけ。 */
internal fun ftutterAttachmentIsPicture(fileName: String): Boolean =
    com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentKind(fileName) == com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentKind.IMAGE

/** 添付のファイル名の前の小さなサムネイル。押すと拡大できるプレビュー。画像でない時・添付が無い時は何も出さない。 */
@Composable
private fun FtutterAttachmentThumbnail(image: com.valoser.futacha.shared.util.SanitizedAttachment?, onOpen: () -> Unit) {
    if (image == null || !ftutterAttachmentIsPicture(image.fileName)) return
    coil3.compose.AsyncImage(
        model = image.bytes,
        imageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader.current,
        contentDescription = "添付画像を大きく見る",
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        modifier = Modifier.padding(end = 6.dp).then(Modifier.size(40.dp))
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
            .clickable(onClick = onOpen)
            .testTag("ftutter-post-attachment-thumbnail")
    )
}

/**
 * The attach button. It asks a picture, a video (M89) or, with a multiple pick on hand, several first (aimg seq41: the
 * multiple pick was three taps deep in その他の機能).
 */
@Composable
private fun FtutterAttachButton(
    pick: () -> Unit,
    pickVideo: () -> Unit,
    multiPick: (() -> Unit)?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("ftutter-post-attach")) {
            Icon(icon, contentDescription = label, tint = tint)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("画像を選ぶ") }, onClick = { open = false; pick() },
                modifier = Modifier.testTag("ftutter-post-attach-one"))
            DropdownMenuItem(text = { Text("動画を選ぶ") }, onClick = { open = false; pickVideo() },
                modifier = Modifier.testTag("ftutter-post-attach-video"))
            if (multiPick != null) DropdownMenuItem(text = { Text(com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_MULTI_PICK_LABEL) },
                onClick = { open = false; multiPick() }, modifier = Modifier.testTag("ftutter-post-attach-multi"))
        }
    }
}
