@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.util.isVideoAttachmentName
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostAttachmentDecision
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentDecisionMessage
import com.valoser.futacha.shared.ui.toshiaki.decideCompatPostAttachment
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlin.math.max
import com.valoser.futacha.shared.ui.picker.PostFormWork

/** The way to the drawing is the attach button (its tap offers "手書き" on such a board: FutaberPostToolsPanel.kt). */
internal const val FUTABER_REPLY_ATTACHMENT_REFUSED_MESSAGE =
    "この板の返信には画像・動画を添付できません。手書きは添付ボタン（カメラ）の「手書き」から添付できます"

/** What to do with a picked or pasted file for this board. */
internal sealed interface FutaberAttachmentVerdict {
    data object Accept : FutaberAttachmentVerdict

    /** Over the board's size limit: an image may be compressed to fit after the user agrees. */
    data object AskCompression : FutaberAttachmentVerdict

    data class Reject(val message: String) : FutaberAttachmentVerdict
    /** A still picture in a format the board does not take (img: WebP): drawn again as JPEG. */
    data object ConvertToJpeg : FutaberAttachmentVerdict
}

internal fun futaberAttachmentVerdict(
    image: ImageData,
    capabilities: BoardPostingCapabilities,
    isReply: Boolean
): FutaberAttachmentVerdict {
    if (isReply && !capabilities.replyAttachmentsAllowed && !image.isHandwriting) {
        return FutaberAttachmentVerdict.Reject(FUTABER_REPLY_ATTACHMENT_REFUSED_MESSAGE)
    }
    val limit = capabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return when (val decision = decideCompatPostAttachment(image, limit, capabilities.supportedExtensions)) {
        ToshiakiPostAttachmentDecision.Accept -> FutaberAttachmentVerdict.Accept
        ToshiakiPostAttachmentDecision.AskImageCompression -> FutaberAttachmentVerdict.AskCompression
        ToshiakiPostAttachmentDecision.ConvertToJpeg -> FutaberAttachmentVerdict.ConvertToJpeg
        else -> FutaberAttachmentVerdict.Reject(toshiakiPostAttachmentDecisionMessage(decision, image.fileName, limit) ?: "このファイルは添付できません")
    }
}

/**
 * The file attached to the post being written. A new pick replaces the old one; a slower
 * earlier compression never overwrites a newer pick. Location data is stripped from images
 * (as the other modes do by default).
 */
@Stable
internal class FutaberAttachment(
    private val scope: CoroutineScope,
    /**
     * Every change of the attachment is asked for when the person acts and only the newest one commits: a slower
     * earlier read or conversion never takes a newer choice's place, nor brings back a removed picture (PostFormWork).
     */
    val work: PostFormWork,
) {
    /** The processed attachment (SanitizedAttachment step 5). */
    var image by mutableStateOf<SanitizedAttachment?>(null)
        private set
    /** True while a change is under way, a picker's read included. */
    val processing: Boolean get() = work.isWorking

    /**
     * Whether a send must wait: a change under way, or a question of the newest pick not answered yet (compress? あぷ小?).
     * Every form decides its send by this alone. A form that asked inline kept its send button on during the question,
     * and the earlier picture went out instead of the one being asked about.
     */
    val holdsTheSend: Boolean get() = work.isWorking || pendingCompression != null || pendingUps != null
    var error by mutableStateOf<String?>(null)
    var pendingCompression by mutableStateOf<ImageData?>(null)
        private set
    /** The change that asked the compression question: one replaced since is not answered. */
    private var compressionAskedBy: AttachmentRequest? = null
    /** A video the board does not take, waiting for "あぷ小へ上げますか？" (aimg seq63), and the question. */
    var pendingUps by mutableStateOf<Pair<ImageData, String>?>(null)
        private set
    /** The change that asked the あぷ小 question: one replaced since is not answered. */
    private var upsAskedBy: AttachmentRequest? = null
    /** あいもげ takes videos itself: no あぷ小 offer there. Set by the writing screen. */
    var aimogeBoard: Boolean = false

    /**
     * 書き込み設定「画像の品質」 (L-B8 C43): with JPG圧縮 every picture is drawn again as JPEG (a GIF, PNG or WebP too, its
     * transparency on white); 高品質 keeps the picture's own format as before. Set by the writing screen.
     */
    var quality: FutaberImageQuality = FutaberImageQuality.High

    /** Puts back a picture that was already accepted (ふたったー風 keeps it across a failed send, T-B3). */
    fun restore(accepted: SanitizedAttachment?) {
        image = accepted
    }

    /** Takes the attachment off: the newest change, so a pick still read or converted puts nothing back. */
    fun clear() {
        clearFor(work.ask())
    }

    /**
     * As [clear], as the form opens for another post: no choice of the person's about that post, so a picture they
     * chose for it before the app ended still comes in ([PostFormWork.askForTheForm]).
     */
    fun clearForAnotherPost() {
        clearFor(work.askForTheForm())
    }

    private fun clearFor(request: AttachmentRequest) {
        val _ = work.commitNow(request) {
            image = null
            pendingCompression = null
            compressionAskedBy = null
            pendingUps = null
            upsAskedBy = null
            error = null
        }
    }

    /** The あぷ小 question was answered "no". */
    fun clearPendingUps() {
        pendingUps = null
        upsAskedBy = null
    }

    /**
     * The あぷ小 question was answered "OK": the video it asked about, only while the pick that asked is still the newest
     * change (null otherwise, and then nothing goes up). The question is gone either way.
     */
    fun takeUpsAnswer(): ImageData? {
        val asked = upsAskedBy
        val video = pendingUps?.first
        pendingUps = null
        upsAskedBy = null
        return video?.takeIf { asked != null && work.isLatest(asked) }
    }

    fun clearError() {
        error = null
    }

    fun cancelCompression() {
        pendingCompression = null
        compressionAskedBy = null
    }

    /**
     * A file handed over by a tap (the shared picture, a drawing, the pasteboard's picture), or brought back from the
     * draft with the [request] taken as the writing opened. True when it is taken (being processed); false when refused
     * or a question is asked first (あぷ小, compression) (audit 2026-12-08 G13).
     */
    @IgnorableReturnValue // a refusal or a question is shown by the attachment itself; the answer is for callers that go on
    fun offer(picked: ImageData, capabilities: BoardPostingCapabilities, isReply: Boolean, request: AttachmentRequest): Boolean {
        if (!work.isLatest(request)) return false
        val processing = decide(picked, capabilities, isReply, request) ?: return false
        val _ = work.start(scope, request) { val _ = processFor(request, processing) }
        return true
    }

    /**
     * A picked file, inside its pick's own change ([request], asked for as the picker opened). True only once it is the
     * attachment; false when refused, failed, a question is asked first, or a newer change replaced it.
     */
    suspend fun take(picked: ImageData, capabilities: BoardPostingCapabilities, isReply: Boolean, request: AttachmentRequest): Boolean {
        if (!work.isLatest(request)) return false
        val processing = decide(picked, capabilities, isReply, request) ?: return false
        return processFor(request, processing)
    }

    /** A drawing saved in the drawing screen: answers whether it is the attachment now, and why not. */
    suspend fun takeDrawing(drawing: ImageData, capabilities: BoardPostingCapabilities, isReply: Boolean): com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved =
        if (work.takeNow(scope) { request -> take(drawing, capabilities, isReply, request) }) com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.Attached
        else com.valoser.futacha.shared.ui.toshiaki.ToshiakiDrawingSaved.NotAttached(error)

    /**
     * A new pick replaces what was there in every way it can end. Its question replaces an earlier one, and a pick that
     * ends in a question or a refusal takes the earlier picture off, as one whose conversion fails does ([processFor]):
     * the person chose to replace it, and a send went with the picture they had replaced.
     */
    private fun decide(picked: ImageData, capabilities: BoardPostingCapabilities, isReply: Boolean, request: AttachmentRequest): FutaberProcessing? {
        error = null
        pendingCompression = null
        compressionAskedBy = null
        pendingUps = null
        upsAskedBy = null
        val attachmentAllowed = !isReply || capabilities.replyAttachmentsAllowed
        when (val ups = com.valoser.futacha.shared.ui.toshiaki.toshiakiVideoUpsOffer(picked, capabilities.supportedExtensions, aimogeBoard, attachmentAllowed)) {
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Offer -> {
                image = null; pendingUps = picked to ups.message; upsAskedBy = request; return null
            }
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Refuse -> { image = null; error = ups.message; return null }
            null -> Unit
        }
        return when (val verdict = futaberAttachmentVerdict(picked, capabilities, isReply)) {
            FutaberAttachmentVerdict.Accept -> finish(picked)
            FutaberAttachmentVerdict.AskCompression -> { image = null; pendingCompression = picked; compressionAskedBy = request; null }
            is FutaberAttachmentVerdict.Reject -> { image = null; error = verdict.message; null }
            FutaberAttachmentVerdict.ConvertToJpeg -> FutaberProcessing("JPEGに変換できませんでした") {
                SanitizedAttachment.metadataDropped(picked, capabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), forceJpeg = true, stripGifMetadata = false)
            }
        }
    }

    /** The user agreed to compress [picked] to the board's limit (only while the pick that asked is the newest). */
    fun compress(picked: ImageData, capabilities: BoardPostingCapabilities) {
        val asked = compressionAskedBy
        pendingCompression = null
        compressionAskedBy = null
        if (asked == null || !work.isLatest(asked)) return
        val jpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, picked.fileName.isVideoAttachmentName())
        val request = work.ask()
        val processing = FutaberProcessing("圧縮できませんでした") {
            SanitizedAttachment.metadataDropped(picked, capabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), forceJpeg = jpeg, stripGifMetadata = false)
        }
        val _ = work.start(scope, request) { val _ = processFor(request, processing) }
    }

    /**
     * P12-12: an あいもげ 2nd/3rd picture of a multiple pick gets what [finish] does to the first: location data removed
     * (a GIF's comment/XMP too), its rotation applied, drawn as JPEG under 「JPG圧縮」.
     */
    suspend fun prepareExtra(picked: ImageData): Result<SanitizedAttachment> =
        SanitizedAttachment.picked(
            picked, forceJpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, picked.fileName.isVideoAttachmentName())
        )

    private fun finish(picked: ImageData): FutaberProcessing {
        if (picked.isHandwriting || picked.fileName.isVideoAttachmentName()) {
            // S-2: a video loses its location boxes, in place and without re-encoding (WebM as it is). SanitizedAttachment
            // step 2: a picture named like a video, or handwriting, loses its GPS in place (the app's own drawing comes
            // back as it is), and what cannot be removed is told as before.
            return FutaberProcessing("画像の位置情報を削除できませんでした") {
                if (picked.isHandwriting) SanitizedAttachment.locationOnly(picked)
                else SanitizedAttachment.video(picked)
            }
        }
        val jpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, isVideo = false)
        return FutaberProcessing(if (jpeg) "JPEGに変換できませんでした" else "画像の位置情報を削除できませんでした") {
            // P12-11 (owner decision 2026-12-06): location removal always applies here, so a kept GIF also loses its
            // comment and XMP blocks (MED-09's strip). The limit is at least the file's size: the GIF always fits.
            SanitizedAttachment.metadataDropped(picked, max(picked.bytes.size, 8 * 1024 * 1024), forceJpeg = jpeg, stripGifMetadata = true)
        }
    }

    /**
     * Runs [processing] and commits its answer only while [request] is still the newest change. A picture that could
     * not be made ready takes the earlier one off too: the person chose to replace it, and a send meanwhile went with
     * the picture they had replaced. True once the new picture is the attachment.
     */
    private suspend fun processFor(request: AttachmentRequest, processing: FutaberProcessing): Boolean {
        val result = try {
            processing.block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        var taken = false
        val _ = work.commitNow(request) {
            result.onSuccess { image = it; taken = true }
                .onFailure { image = null; error = it.message ?: processing.failureMessage }
        }
        return taken
    }
}

internal typealias AttachmentRequest = com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>

private class FutaberProcessing(val failureMessage: String, val block: suspend () -> Result<SanitizedAttachment>)

/**
 * The pictures of posts that failed after their screen was gone, by draft, as long as the app: the draft keeps only the
 * text (unless the setting keeps pictures too). In memory, bounded: the oldest go first, the newest always stays.
 */
internal class FutaberFailedPictures(private val maxCount: Int = 5, private val maxBytes: Long = 32L * 1024 * 1024) {
    private val pictures = LinkedHashMap<String, SanitizedAttachment>()

    @Synchronized fun failed(draftKey: String, picture: SanitizedAttachment) {
        val _ = pictures.remove(draftKey)
        pictures[draftKey] = picture
        while (pictures.size > 1 && (pictures.size > maxCount || pictures.values.sumOf { it.bytes.size.toLong() } > maxBytes)) {
            val _ = pictures.remove(pictures.keys.first())
        }
    }

    /** The picture of [draftKey]'s failed post, given back once. */
    @Synchronized fun take(draftKey: String): SanitizedAttachment? = pictures.remove(draftKey)
}

internal val futaberFailedPictures = FutaberFailedPictures()
