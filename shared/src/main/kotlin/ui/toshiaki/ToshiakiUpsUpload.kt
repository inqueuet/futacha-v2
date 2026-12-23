@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.network.RequestNotSentException
import com.valoser.futacha.shared.network.http.*
import com.valoser.futacha.shared.util.readResponseBody
import com.valoser.futacha.shared.site.stableCompatHash
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.TextEncoding
import com.valoser.futacha.shared.util.sanitizeForShiftJis
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.MimeType
import com.valoser.futacha.shared.network.http.HttpHeaders
import kotlinx.coroutines.delay
import kotlin.random.Random
import kotlin.time.Clock
import com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES

private const val TOSHIAKI_UPS_MAX_BYTES = 3_000_000
/** The most an あぷ小 comment sends; the field takes no more, and a longer one is refused, never cut. */
internal const val TOSHIAKI_UPS_COMMENT_MAX_CHARS = 1000
private const val TOSHIAKI_UPS_ENDPOINT = "https://dec.2chan.net/up2/up.php"
private const val TOSHIAKI_UPS_INDEX = "https://dec.2chan.net/up2/up.htm"
private const val TOSHIAKI_UPS_RESPONSE_MAX_BYTES = 2 * 1024 * 1024
private val toshiakiUpsErrorRegex = Regex("<font[^>]*color=red[^>]*><b>(.*?)<br><br>", RegexOption.IGNORE_CASE)
private val toshiakiUpsHtmlTagRegex = Regex("<[^>]+>")
private val toshiakiUpsUploadedFileRegex = Regex(
    "(?:href|src)[${REGEX_SPACE}]*=[${REGEX_SPACE}]*['\"][^'\"]*/(fu\\p{Nd}{5,10}\\.[0-9a-z]{2,4})['\"]",
    RegexOption.IGNORE_CASE
)
private val toshiakiUpsUnsafeFileNameRegex = Regex("[^A-Za-z0-9._-]")

internal suspend fun uploadCompatUps(
    client: FutachaHttp,
    attachment: SanitizedAttachment,
    comment: String,
    deleteKey: String,
    appVersion: String,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds(),
    publishDelayMillis: Long = 1_000L,
    tokenNonce: Long = Random.nextLong()
): Result<String> = runSuspendCatchingPreservingCancellation upload@{
    require(attachment.bytes.isNotEmpty()) { "ファイルの準備に失敗しました" }
    require(attachment.bytes.size <= TOSHIAKI_UPS_MAX_BYTES) { "ファイルサイズ超過です\n3000KBまで" }
    require(deleteKey.isNotBlank()) { "削除キーがありません" }
    // Refused whole before anything is sent: the comment was cut to its first 1000 characters, unseen.
    require(comment.length <= TOSHIAKI_UPS_COMMENT_MAX_CHARS) { "コメントは${TOSHIAKI_UPS_COMMENT_MAX_CHARS}文字までです" }
    // A per-upload random part, so another person's same-named file in the same millisecond never matches
    // (audit 50). The same token is used for every index read of this upload.
    val token = stableCompatHash("${attachment.fileName}:$nowEpochMillis:$tokenNonce")
    // Whether the uploader answered: a failure before its answer (the connection cut, no answer in time) leaves the file
    // perhaps taken, and is told so ([UpsUploadResultUnknown]); only one refused before sending is a plain failure.
    var answered = false
    val responseBody = try {
        readResponseBody { client.execute(HttpRequestSpec(
        HttpMethodName.POST,
        TOSHIAKI_UPS_ENDPOINT,
        headers = listOf(
            HttpHeaders.CacheControl to "no-cache",
            HttpHeaders.Pragma to "no-cache",
            HttpHeaders.Referrer to "https://dec.2chan.net/up2/",
        ),
        // The port writes `form-data; name="…"` itself; a part adds only its filename (as the board posts do).
        body = HttpBodySpec.Multipart(listOf(
            MultipartPart.Text("mode", "reg"),
            // up2 is a Shift_JIS page: a plain String part is sent as UTF-8
            // and the comment was garbled. Encode it like the board forms do.
            MultipartPart.Binary(
                "com",
                toshiakiUpsShiftJisCommentBytes("$comment $token$appVersion"),
                listOf(HttpHeaders.ContentType to "text/plain; charset=Shift_JIS"),
            ),
            MultipartPart.Text("pass", deleteKey),
            MultipartPart.Binary(
                "up",
                attachment.bytes,
                listOf(
                    HttpHeaders.ContentDisposition to "filename=\"${safeUpsFileName(attachment.fileName)}\"",
                    HttpHeaders.ContentType to toshiakiUpsContentType(attachment.fileName).toString(),
                ),
            ),
        )),
    )) { response ->
        answered = true
        // Only a definite refusal is told as one.
        if (!response.isSuccess && !com.valoser.futacha.shared.network.isDefiniteWriteRefusal(response.status)) throw UpsUploadResultUnknown("Http ${response.status} Error")
        if (!response.isSuccess) error("Http ${response.status} Error")
        try {
            readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, TOSHIAKI_UPS_RESPONSE_MAX_BYTES)
        } catch (unread: java.io.IOException) {
            throw UpsUploadResultUnknown(unread.message ?: "応答を読めませんでした", unread)
        }
    } }
    } catch (failure: java.io.IOException) {
        // The connection cut, no answer in time: the file may be there. Refused before sending is a plain failure.
        if (answered || failure is RequestNotSentException) throw failure
        throw UpsUploadResultUnknown(failure.message ?: "応答がありませんでした", failure)
    }
    val errorMessage = toshiakiUpsErrorRegex
        .find(responseBody.replace('\n', ' '))?.groupValues?.getOrNull(1)
    if (!errorMessage.isNullOrBlank()) {
        error(
            "アップローダーからエラーが返されました\n" +
                errorMessage.replace(toshiakiUpsHtmlTagRegex, "").trim()
        )
    }

    // The old client waits briefly for up.php to publish the row, then finds the
    // generated fuXXXXX.ext name in up.htm. Keep that observable behavior instead
    // of inventing a URL from the local filename. The POST was accepted, so only the
    // index is read again (never a second POST) when the row is not there yet (audit 49).
    var failure = "アップロードしたファイルが見つかりません"
    for (attempt in 1..TOSHIAKI_UPS_INDEX_ATTEMPTS) {
        delay(publishDelayMillis * attempt)
        val indexBody = runSuspendCatchingPreservingCancellation {
            readResponseBody {
                client.get(TOSHIAKI_UPS_INDEX) { response ->
                    if (!response.isSuccess) {
                        error("トップページが取得できませんでした\nHTTP status ${response.status} error")
                    }
                    readBoundedHttpResponseText(response, BodyStatuses.SuccessOnly, TOSHIAKI_UPS_RESPONSE_MAX_BYTES)
                }
            }
        }.getOrElse { error ->
            failure = error.message ?: failure
            null
        } ?: continue
        findCompatUpsUploadedFileName(indexBody, token)?.let { return@upload it }
        failure = "アップロードしたファイルが見つかりません"
    }
    throw UpsUploadResultUnknown(failure)
}

/**
 * An upload to あぷ小 that was sent, or may have been, whose result is not known: no answer came, the connection was cut,
 * the answer could not be read, the server failed, or the file was not found in the index afterwards. Its message ends
 * with [TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED], which every mode shows, so a resend that would make a second file is never
 * invited as if nothing had been sent. Before, a lost answer to the POST was told as a plain failure.
 */
internal class UpsUploadResultUnknown(detail: String, cause: Throwable? = null) :
    IllegalStateException("$detail\n$TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED", cause)

/** The index reads after an accepted POST: 1 s, 2 s and 3 s apart with the default delay. */
private const val TOSHIAKI_UPS_INDEX_ATTEMPTS = 3

/** Added to an index failure after the uploader accepted the POST: sending again may make a duplicate file. */
internal const val TOSHIAKI_UPS_MAY_HAVE_BEEN_ACCEPTED = "アップロードは受け付けられた可能性があります。あぷ小の一覧を確認してから送り直してください"

/** Shift_JIS bytes of the uploader comment; characters outside Shift_JIS become numeric references. */
internal fun toshiakiUpsShiftJisCommentBytes(comment: String): ByteArray =
    TextEncoding.encodeToShiftJis(sanitizeForShiftJis(comment).sanitizedText)

internal fun isCompatUpsUploadSizeAllowed(size: Int): Boolean = size in 1..TOSHIAKI_UPS_MAX_BYTES

/**
 * あぷ小 picker read limit (review 2026-11-11).  The pickers used the platform default (8,192,000 bytes), so a
 * phone photo over 8MB was refused while reading and the user saw only 「添付ファイルが読み込めません」 — on img
 * replies あぷ小 is the only way to attach.  Read as much as the normal posting picker, then shrink.
 */
internal const val TOSHIAKI_UPS_PICKER_MAX_BYTES: Long = POST_ATTACHMENT_MAX_BYTES

private val TOSHIAKI_UPS_SHRINKABLE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp")

/** Result of [prepareCompatUpsUpload]: the image to upload, and whether it was shrunk to fit 3000KB. */
internal data class ToshiakiUpsPrepared(val image: SanitizedAttachment, val shrunk: Boolean)

/**
 * Picture over the あぷ小 limit: shrink it (the normal posting compression, which also drops location metadata)
 * instead of refusing.  GIF, video and anything that still does not fit fail, and the caller shows its own
 * mode's size message.
 */
internal suspend fun prepareCompatUpsUpload(picked: SanitizedAttachment): Result<ToshiakiUpsPrepared> {
    if (isCompatUpsUploadSizeAllowed(picked.bytes.size)) return Result.success(ToshiakiUpsPrepared(picked, shrunk = false))
    val extension = picked.fileName.substringAfterLast('.', "").lowercase()
    if (picked.bytes.isEmpty() || extension !in TOSHIAKI_UPS_SHRINKABLE_EXTENSIONS) {
        return Result.failure(IllegalArgumentException("too large"))
    }
    // compressCompatPostImage keeps cancellation; the size check is plain (no runCatching that would swallow it).
    return SanitizedAttachment.metadataDropped(picked.image, TOSHIAKI_UPS_MAX_BYTES, stripGifMetadata = false).fold(
        onSuccess = { shrunk ->
            if (isCompatUpsUploadSizeAllowed(shrunk.bytes.size)) Result.success(ToshiakiUpsPrepared(shrunk, shrunk = true))
            else Result.failure(IllegalArgumentException("still too large"))
        },
        onFailure = { error -> if (error is kotlin.coroutines.cancellation.CancellationException) throw error else Result.failure(error) }
    )
}

/** What one picture picked for あぷ小 became ([prepareCompatUpsPick]). */
internal sealed interface ToshiakiUpsPick {
    data class Ready(val prepared: ToshiakiUpsPrepared) : ToshiakiUpsPick
    /** The location could not be removed: nothing is uploaded (the mode shows its own location message). */
    data object StripFailed : ToshiakiUpsPick
    /** Over the limit even after shrinking (the mode shows its own size message). */
    data object TooLarge : ToshiakiUpsPick
}

/**
 * Final audit S-1 (owner 2026-12-06: 「位置情報は消そう」): a single picture picked for あぷ小 first gets [strip], the
 * location/EXIF removal the mode gives its attachment (SanitizedAttachment step 5: every mode passes one), then the
 * size handling. A picture [strip] fails on is never uploaded as picked.
 */
internal suspend fun prepareCompatUpsPick(picked: ImageData, strip: suspend (ImageData) -> Result<SanitizedAttachment>): ToshiakiUpsPick {
    val stripped = strip(picked).getOrElse { error ->
        if (error is kotlin.coroutines.cancellation.CancellationException) throw error
        return ToshiakiUpsPick.StripFailed
    }
    val prepared = prepareCompatUpsUpload(stripped).getOrNull() ?: return ToshiakiUpsPick.TooLarge
    return ToshiakiUpsPick.Ready(prepared)
}

internal const val TOSHIAKI_UPS_SHRUNK_NOTICE = "あぷ小の3000KBに収まるよう画像を縮小しました"

/**
 * Finds the generated filename from the same table row as the stable upload
 * token.  The token is in the comment column, after the filename column; a
 * plain substringAfter(token) scan therefore returned the next row's file
 * whenever the list was rendered newest-first (the reported one-file offset).
 */
internal fun findCompatUpsUploadedFileName(indexBody: String, token: String): String? {
    if (token.isBlank()) return null
    val tokenIndex = indexBody.indexOf(token)
    if (tokenIndex < 0) return null
    val rowStart = indexBody.lastIndexOf("<tr", startIndex = tokenIndex, ignoreCase = true)
    val rowEnd = indexBody.indexOf("</tr>", startIndex = tokenIndex, ignoreCase = true)
    if (rowStart < 0 || rowEnd <= tokenIndex) return null
    val row = indexBody.substring(rowStart, rowEnd)
    return toshiakiUpsUploadedFileRegex.find(row)?.groupValues?.getOrNull(1)
}

private fun safeUpsFileName(fileName: String): String =
    fileName.substringAfterLast('/').substringAfterLast('\\')
        .replace(toshiakiUpsUnsafeFileNameRegex, "_")
        .ifBlank { "upload.bin" }

private fun toshiakiUpsContentType(fileName: String): MimeType = when (
    fileName.substringAfterLast('.', "").lowercase()
) {
    "jpg", "jpeg" -> MimeType.Jpeg
    "png" -> MimeType.Png
    "gif" -> MimeType.Gif
    "webp" -> MimeType.parse("image/webp")
    "webm" -> MimeType.parse("video/webm")
    "mp4" -> MimeType.Mp4
    else -> MimeType.OctetStream
}
