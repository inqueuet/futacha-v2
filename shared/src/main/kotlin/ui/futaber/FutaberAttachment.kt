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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import com.valoser.futacha.shared.util.launchAlwaysCleaning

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
internal class FutaberAttachment(private val scope: CoroutineScope) {
    /** The processed attachment (SanitizedAttachment step 5). */
    var image by mutableStateOf<SanitizedAttachment?>(null)
        private set
    var processing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var pendingCompression by mutableStateOf<ImageData?>(null)
        private set
    /** A video the board does not take, waiting for "あぷ小へ上げますか？" (aimg seq63), and the question. */
    var pendingUps by mutableStateOf<Pair<ImageData, String>?>(null)
        private set
    /** あいもげ takes videos itself: no あぷ小 offer there. Set by the writing screen. */
    var aimogeBoard: Boolean = false
    private var job: Job? = null

    /**
     * 書き込み設定「画像の品質」 (L-B8 C43): with JPG圧縮 every picture is drawn again as JPEG (a GIF, PNG or WebP too, its
     * transparency on white); 高品質 keeps the picture's own format as before. Set by the writing screen.
     */
    var quality: FutaberImageQuality = FutaberImageQuality.High

    /** Puts back a picture that was already accepted (ふたったー風 keeps it across a failed send, T-B3). */
    fun restore(accepted: SanitizedAttachment?) {
        image = accepted
    }

    fun clear() {
        job?.cancel()
        job = null
        processing = false
        image = null
        pendingCompression = null
        pendingUps = null
        error = null
    }

    /** The あぷ小 question was answered (either way). */
    fun clearPendingUps() {
        pendingUps = null
    }

    fun clearError() {
        error = null
    }

    fun cancelCompression() {
        pendingCompression = null
    }

    /**
     * A file the user picked or pasted. True when it is taken (being processed); false when refused or a question is
     * asked first (あぷ小, compression) (audit 2026-12-08 G13).
     */
    @IgnorableReturnValue // a refusal or a question is shown by the attachment itself; the answer is for callers that go on
    fun offer(picked: ImageData, capabilities: BoardPostingCapabilities, isReply: Boolean): Boolean {
        error = null
        val attachmentAllowed = !isReply || capabilities.replyAttachmentsAllowed
        when (val ups = com.valoser.futacha.shared.ui.toshiaki.toshiakiVideoUpsOffer(picked, capabilities.supportedExtensions, aimogeBoard, attachmentAllowed)) {
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Offer -> { pendingUps = picked to ups.message; return false }
            is com.valoser.futacha.shared.ui.toshiaki.ToshiakiVideoUpsOffer.Refuse -> { error = ups.message; return false }
            null -> Unit
        }
        return when (val verdict = futaberAttachmentVerdict(picked, capabilities, isReply)) {
            FutaberAttachmentVerdict.Accept -> { finish(picked); true }
            FutaberAttachmentVerdict.AskCompression -> { pendingCompression = picked; false }
            is FutaberAttachmentVerdict.Reject -> { error = verdict.message; false }
            FutaberAttachmentVerdict.ConvertToJpeg -> {
                process("JPEGに変換できませんでした") {
                    SanitizedAttachment.metadataDropped(picked, capabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), forceJpeg = true, stripGifMetadata = false)
                }
                true
            }
        }
    }

    /** The user agreed to compress [picked] to the board's limit. */
    fun compress(picked: ImageData, capabilities: BoardPostingCapabilities) {
        pendingCompression = null
        val jpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, picked.fileName.isVideoAttachmentName())
        process("圧縮できませんでした") {
            SanitizedAttachment.metadataDropped(picked, capabilities.maxFileSizeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), forceJpeg = jpeg, stripGifMetadata = false)
        }
    }

    /**
     * P12-12: an あいもげ 2nd/3rd picture of a multiple pick gets what [finish] does to the first: location data removed
     * (a GIF's comment/XMP too), its rotation applied, drawn as JPEG under 「JPG圧縮」.
     */
    suspend fun prepareExtra(picked: ImageData): Result<SanitizedAttachment> =
        SanitizedAttachment.picked(
            picked, forceJpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, picked.fileName.isVideoAttachmentName())
        )

    private fun finish(picked: ImageData) {
        if (picked.isHandwriting || picked.fileName.isVideoAttachmentName()) {
            // S-2: a video loses its location boxes, in place and without re-encoding (WebM as it is). SanitizedAttachment
            // step 2: a picture named like a video, or handwriting, loses its GPS in place (the app's own drawing comes
            // back as it is), and what cannot be removed is told as before.
            process("画像の位置情報を削除できませんでした") {
                if (picked.isHandwriting) SanitizedAttachment.locationOnly(picked)
                else SanitizedAttachment.video(picked)
            }
            return
        }
        val jpeg = futaberRedrawsAsJpeg(quality, picked.isHandwriting, isVideo = false)
        process(if (jpeg) "JPEGに変換できませんでした" else "画像の位置情報を削除できませんでした") {
            // P12-11 (owner decision 2026-12-06): location removal always applies here, so a kept GIF also loses its
            // comment and XMP blocks (MED-09's strip). The limit is at least the file's size: the GIF always fits.
            SanitizedAttachment.metadataDropped(picked, max(picked.bytes.size, 8 * 1024 * 1024), forceJpeg = jpeg, stripGifMetadata = true)
        }
    }

    private fun process(failureMessage: String, block: suspend () -> Result<SanitizedAttachment>) {
        job?.cancel()
        processing = true
        val launched = scope.launchAlwaysCleaning(cleanUp = { self ->
            if (job === self) {
                job = null
                processing = false
            }
        }) {
            val self = coroutineContext[Job]
            try {
                val result = block()
                if (job !== self) return@launchAlwaysCleaning
                result.onSuccess { image = it }.onFailure { error = it.message ?: failureMessage }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (job === self) error = failure.message ?: failureMessage
            }
        }
        job = launched
    }
}
