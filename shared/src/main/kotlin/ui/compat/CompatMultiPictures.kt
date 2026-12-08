package com.valoser.futacha.shared.ui.compat

import com.valoser.futacha.shared.repo.aimoge.AIMOGE_EXTRA_PICTURES_MAX
import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.ui.board.isVideoAttachmentName
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.PickedPicture
import com.valoser.futacha.shared.util.SanitizedAttachment
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.CancellationException

/** How many pictures one pick may bring on a Futaba board (1 attachment and the rest to あぷ小, one by one). */
internal const val COMPAT_MULTI_PICK_FUTABA_MAX = 10

internal const val COMPAT_MULTI_PICK_LABEL = "画像・動画を複数選択"

internal fun compatMultiPickMax(isAimoge: Boolean): Int = if (isAimoge) AIMOGE_EXTRA_PICTURES_MAX + 1 else COMPAT_MULTI_PICK_FUTABA_MAX

/** Where each picked picture goes. */
internal data class CompatPictureSplit<T>(
    /** Becomes the post's attachment (null: the post already has one, or the board takes none). */
    val attachment: T?,
    /** Futaba: uploaded to あぷ小 in turn, their names added to the body. */
    val uploads: List<T>,
    /** あいもげ: sent with the post as its 2nd and 3rd pictures. */
    val aimogeExtras: List<T>,
    /** Left out over the limit. */
    val dropped: Int
)

internal fun splitCompatPictures(
    picked: List<ImageData>,
    current: SanitizedAttachment?,
    attachmentAllowed: Boolean,
    isAimoge: Boolean,
    boardUrl: String = "",
    owner: Any? = null
): CompatPictureSplit<ImageData> = splitPictures(picked, current != null, attachmentAllowed, isAimoge, boardUrl, owner) { it.isHandwriting }

private fun <T> splitPictures(
    picked: List<T>,
    hasCurrent: Boolean,
    attachmentAllowed: Boolean,
    isAimoge: Boolean,
    boardUrl: String,
    owner: Any?,
    isHandwriting: (T) -> Boolean
): CompatPictureSplit<T> {
    val takesFirst = !hasCurrent && attachmentAllowed
    val first = picked.firstOrNull()?.takeIf { takesFirst && !isHandwriting(it) }
    val rest = if (first != null) picked.drop(1) else picked
    if (isAimoge) {
        // The 2nd and 3rd ride with a picture: none without one.
        if (first == null && !hasCurrent) return CompatPictureSplit(null, emptyList(), emptyList(), picked.size)
        val already = if (first == null) AimogePendingExtras.of(boardUrl, owner).size else 0
        val room = (AIMOGE_EXTRA_PICTURES_MAX - already).coerceAtLeast(0)
        return CompatPictureSplit(first, emptyList(), rest.take(room), (rest.size - room).coerceAtLeast(0))
    }
    val room = COMPAT_MULTI_PICK_FUTABA_MAX - (if (first != null) 1 else 0)
    return CompatPictureSplit(first, rest.take(room), emptyList(), (rest.size - room).coerceAtLeast(0))
}

/**
 * Applies a pick: the first becomes the attachment, the rest go to あぷ小 (Futaba) one after another, or are held to
 * go with the あいもげ post. Returns the message to show. A failed upload stops nothing: the names that went up stay.
 * The first picture is handed to the form as picked ([setAttachment]: the form processes it as any other pick, and
 * says whether it took it). Empty when there is nothing to say beyond what the form itself shows (it refused the first
 * picture or asks about it, and nothing else was done): the caller shows no message then.
 */
internal suspend fun applyCompatPickedPictures(
    picked: List<PickedPicture>,
    current: SanitizedAttachment?,
    attachmentAllowed: Boolean,
    isAimoge: Boolean,
    boardUrl: String,
    setAttachment: (ImageData) -> Boolean,
    upload: (suspend (SanitizedAttachment) -> String)?,
    appendName: (String) -> Unit,
    /** The form picking ([rememberAimogeExtrasOwner]): the あいもげ pictures go only with its post. */
    owner: Any? = null,
    /**
     * P12-12: what the mode does to its first picture (location/EXIF removal, rotation), for the あいもげ 2nd and 3rd
     * pictures. A picture it fails on is left out, never sent unstripped.
     */
    prepareExtra: suspend (ImageData) -> Result<SanitizedAttachment>,
    /**
     * C-2: the same for the pictures that go to あぷ小 (Futaba boards), before its own size handling; a picture it fails
     * on is not uploaded (counted as not uploaded), never sent unstripped.
     */
    prepareUpload: suspend (ImageData) -> Result<SanitizedAttachment>,
    /** What the pick itself tells (rememberMultipleImagePickerLauncher's notice); it comes first in the message. */
    notice: String? = null
): String = try {
    // Owner 2026-12-07 (external review 12-07): the pictures wait in temp files and are read one at a time.
    applyPictures(
        picked, PickedPicture::read, PickedPicture::isHandwriting, current, attachmentAllowed, isAimoge, boardUrl,
        setAttachment, upload, appendName, owner, { prepareExtra(it.read()) }, { prepareUpload(it.read()) }, notice
    )
} finally {
    picked.forEach(PickedPicture::discard)
}

/**
 * としあき(仮)'s pick (design 2-2): every picture loses its place first, one at a time, and waits in a temp file again
 * for [applyCompatPreparedPictures]. One that cannot fails the whole pick, as before; nothing is left behind.
 */
internal suspend fun locateCompatPickedPictures(picked: List<PickedPicture>): List<SanitizedAttachment.Stashed> {
    val located = mutableListOf<SanitizedAttachment.Stashed>()
    var done = false
    try {
        for (picture in picked) {
            located += SanitizedAttachment.Stashed.of(SanitizedAttachment.locationOnly(picture.read()).getOrThrow(), picture.directory)
            picture.discard()
        }
        done = true
        return located
    } finally {
        if (!done) located.forEach(SanitizedAttachment.Stashed::discard)
        picked.forEach(PickedPicture::discard)
    }
}

/**
 * [applyCompatPickedPictures] for pictures that already lost their place (としあき(仮), design 2-2: its pick goes
 * through the location strip once, first). The 2nd and 3rd pictures and the あぷ小 ones go as they are; the first one
 * is handed to the form ([setAttachment]), which takes it as it takes any picture.
 */
internal suspend fun applyCompatPreparedPictures(
    picked: List<SanitizedAttachment.Stashed>,
    current: SanitizedAttachment?,
    attachmentAllowed: Boolean,
    isAimoge: Boolean,
    boardUrl: String,
    setAttachment: (ImageData) -> Boolean,
    upload: (suspend (SanitizedAttachment) -> String)?,
    appendName: (String) -> Unit,
    owner: Any? = null,
    /** As [applyCompatPickedPictures]'s. */
    notice: String? = null
): String = try {
    applyPictures(
        picked, { it.read().image }, SanitizedAttachment.Stashed::isHandwriting, current, attachmentAllowed, isAimoge, boardUrl,
        setAttachment, upload, appendName, owner, { Result.success(it.read()) }, { Result.success(it.read()) }, notice
    )
} finally {
    picked.forEach(SanitizedAttachment.Stashed::discard)
}

private suspend fun <T> applyPictures(
    picked: List<T>,
    /** Reads one picture (from its temp file): each is read when it is used, and let go after. */
    read: suspend (T) -> ImageData,
    isHandwriting: (T) -> Boolean,
    current: SanitizedAttachment?,
    attachmentAllowed: Boolean,
    isAimoge: Boolean,
    boardUrl: String,
    setAttachment: (ImageData) -> Boolean,
    upload: (suspend (SanitizedAttachment) -> String)?,
    appendName: (String) -> Unit,
    owner: Any?,
    prepareExtra: suspend (T) -> Result<SanitizedAttachment>,
    prepareUpload: suspend (T) -> Result<SanitizedAttachment>,
    notice: String?
): String {
    val split = splitPictures(picked, current != null, attachmentAllowed, isAimoge, boardUrl, owner, isHandwriting)
    // Read once: the form gets this object, and the あいもげ pictures are paired with this same one.
    val firstImage = split.attachment?.let { read(it) }
    // Audit 2026-12-08 G13: a form that refused the picture or asks first (compress?) said 「1枚目を添付しました」 too.
    val firstTaken = firstImage?.let(setAttachment) ?: false
    // External review 2026-12-08: the pick's own notice (a picture that could not be read, which one is first instead)
    // first; shown before, it was replaced by this message at once.
    val parts = listOfNotNull(notice).toMutableList()
    if (firstTaken) parts += "1枚目を添付しました"
    if (isAimoge) {
        // The picture the extras go with, as picked (AimogePendingExtras' Held.first, design 3).
        val first = firstImage ?: current?.image
        var unprepared = 0
        // F-5: a post sent while these are still being prepared waits for them (AimogePendingExtras.captureForPost).
        val preparingFor = owner?.takeIf { first != null && split.aimogeExtras.isNotEmpty() }
        preparingFor?.let { AimogePendingExtras.beginPreparing(it, boardUrl) }
        try {
            val extras = if (first == null) emptyList() else split.aimogeExtras.mapNotNull { image ->
                try {
                    prepareExtra(image).getOrThrow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unprepared++
                    null
                }
            }
            if (first != null && extras.isNotEmpty()) {
                val kept = if (split.attachment != null) emptyList() else AimogePendingExtras.of(boardUrl, owner)
                AimogePendingExtras.set(boardUrl, kept + extras, owner, first)
                parts += "ほか${extras.size}枚をあいもげへ一緒に送ります（合わせて${1 + AimogePendingExtras.of(boardUrl).size}枚）"
            } else if (split.attachment != null) AimogePendingExtras.clear()
        } finally {
            preparingFor?.let(AimogePendingExtras::endPreparing)
        }
        if (unprepared > 0) parts += "${unprepared}枚は位置情報を削除できなかったので使いません"
        if (first == null) parts += "あいもげでは2枚目からは1枚目の添付と一緒に送ります"
    } else if (split.uploads.isNotEmpty()) {
        if (upload == null) {
            parts += "あぷ小へ上げられないため、2枚目からは使いません"
        } else {
            var failed = 0
            var maybeAccepted = 0
            var done = 0
            for (image in split.uploads) {
                try {
                    val stripped = prepareUpload(image).getOrThrow()
                    val prepared = prepareCompatUpsUpload(stripped).getOrThrow()
                    appendName(upload(prepared.image))
                    done++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Audit 2026-12-08 G14: sent, but its list could not be read afterwards: it may be on あぷ小 already,
                    // so it is not told as failed (sending it again would put it there twice).
                    if (e.message?.contains(COMPAT_UPS_MAY_HAVE_BEEN_ACCEPTED) == true) maybeAccepted++ else failed++
                }
            }
            if (done > 0) parts += "${done}枚をあぷ小へ上げ、本文にファイル名を足しました"
            if (maybeAccepted > 0) parts += "${maybeAccepted}枚は受け付けられた可能性があります。あぷ小の一覧を確認してください"
            if (failed > 0) parts += "${failed}枚はあぷ小へ上げられませんでした"
        }
    }
    if (split.dropped > 0) parts += "${split.dropped}枚は数の上限を超えたので使いません"
    // The form tells its own refusal or question.
    if (parts.isEmpty() && split.attachment != null && !firstTaken) return ""
    return parts.joinToString("。").ifEmpty { "画像を使えませんでした" }
}

/**
 * A picked picture with its location/EXIF data removed and its rotation applied, as futacha (its toggle on), ふたばー風
 * and ふたったー風 treat their first picture: handwriting passes as it is; a video loses only its location boxes
 * (S-2, [stripCompatVideoLocation]: MP4/MOV/M4V/3GP boxes, WebM place tags, no re-encoding); the limit is at least the file's
 * own size, so nothing is shrunk. [forceJpeg]: ふたばー風's 「JPG圧縮」.
 */
internal suspend fun stripCompatPickedPicture(image: ImageData, forceJpeg: Boolean = false): Result<ImageData> {
    // SanitizedAttachment step 2 (N3): handwriting is checked too - the app's own drawing comes back as it is.
    if (image.isHandwriting) return stripCompatLocationChecked(image)
    if (image.fileName.isVideoAttachmentName()) return stripCompatVideoChecked(image)
    return compressCompatPostImage(image, maxOf(image.bytes.size, 8 * 1024 * 1024), forceJpeg = forceJpeg, stripGifMetadata = true)
}

/**
 * The form's hold on the あいもげ pictures it picked (audit PST-01): pass the returned owner to
 * [applyCompatPickedPictures]. The pictures are forgotten when [attachment] is removed or replaced by another picture.
 * When [keys] change (another thread or board) or the form leaves the screen they are put aside under the old keys
 * (final audit Z-1/Z-2/F-1): the form with those keys back on screen with the same first picture (a failed post
 * reopened, the post screen opened again) takes them again; they are never sent while put aside. [matchContent]: the
 * form reads its picture back from a file (としあき(仮)'s draft), so the same bytes count as the same picture.
 */
@androidx.compose.runtime.Composable
internal fun rememberAimogeExtrasOwner(attachment: SanitizedAttachment?, vararg keys: Any?, matchContent: Boolean = false): Any {
    val owner = androidx.compose.runtime.remember(*keys) { Any() }
    val keyList = keys.toList()
    androidx.compose.runtime.DisposableEffect(owner) { onDispose { AimogePendingExtras.park(owner, keyList) } }
    val slot = AimogePendingExtras.changes.collectAsState()
    androidx.compose.runtime.LaunchedEffect(owner, attachment, slot.value) {
        AimogePendingExtras.follow(owner, attachment, keyList, matchContent)
    }
    return owner
}

/** The video kinds あぷ小 (dec.2chan.net/up2/up.htm, read 2026-11-18) lists among its extensions. */
internal val COMPAT_UPS_VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov", "m4v", "3gp", "3g2", "avi", "flv", "f4v", "mkv", "mpeg", "mpg", "wmv", "asf")

/** あぷ小's size limit (3.0M on its page; [uploadCompatUps] checks the same). */
internal const val COMPAT_UPS_VIDEO_MAX_BYTES = 3_000_000

/** A video the board's own attachment does not take: offered to あぷ小 instead (aimg seq63). */
internal sealed interface CompatVideoUpsOffer {
    val message: String

    /** Ask "あぷ小へ上げて、本文にファイル名を入れますか？". */
    data class Offer(override val message: String) : CompatVideoUpsOffer

    /** Not even あぷ小 takes it (over 3000KB): refused with the reason. */
    data class Refuse(override val message: String) : CompatVideoUpsOffer
}

internal const val COMPAT_VIDEO_UPS_TITLE = "あぷ小へ上げますか？"

/**
 * Null when the board takes [video] as it is (or it is not a video, or the board is あいもげ, which takes videos itself);
 * otherwise what to ask or say. [attachmentAllowed] false (an img/b reply) also offers あぷ小 for a video.
 */
internal fun compatVideoUpsOffer(
    video: ImageData,
    supportedExtensions: Set<String>,
    isAimoge: Boolean,
    attachmentAllowed: Boolean = true
): CompatVideoUpsOffer? {
    if (isAimoge || video.isHandwriting || video.bytes.isEmpty()) return null
    val extension = compatPostAttachmentExtension(video.fileName)
    if (extension !in COMPAT_UPS_VIDEO_EXTENSIONS) return null
    if (attachmentAllowed && supportedExtensions.any { it.equals(extension, ignoreCase = true) }) return null
    val label = extension.uppercase()
    if (video.bytes.size > COMPAT_UPS_VIDEO_MAX_BYTES) {
        return CompatVideoUpsOffer.Refuse("この板は${label}を添付できません。あぷ小も3000KBまでのため、この動画は上げられません")
    }
    return CompatVideoUpsOffer.Offer("この板は${label}を添付できません。あぷ小へ上げて、本文にファイル名を入れますか？")
}

/** Uploads [video] to あぷ小 and adds its name to the body; returns the message to show. */
internal suspend fun uploadCompatVideoToUps(
    video: SanitizedAttachment,
    upload: (suspend (SanitizedAttachment) -> String)?,
    appendName: (String) -> Unit
): String {
    if (upload == null) return "あぷ小へ上げられません（通信の準備ができていません）"
    return try {
        val name = upload(video)
        appendName(name)
        "$name をあぷ小へ上げ、本文にファイル名を足しました"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "あぷ小へ上げられませんでした" + (e.message?.takeIf(String::isNotBlank)?.let { ": $it" } ?: "")
    }
}
