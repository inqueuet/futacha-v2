@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki


import com.valoser.futacha.shared.ui.rememberNewestCall
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.util.cutText
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.FUTABA_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.network.defaultBoardPostingCapabilities
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.shiftJisSanitizedByteCount
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import com.valoser.futacha.shared.network.http.get
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.net.toUri
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint
import android.content.pm.ActivityInfo
import androidx.exifinterface.media.ExifInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.speech.RecognizerIntent
import android.telephony.TelephonyManager
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.classic.ClassicImagePhash
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import com.valoser.futacha.shared.util.CompatImageOrientation
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.compatExifOrientationTransform
import com.valoser.futacha.shared.util.compatPostLosslessSanitizedImage
import com.valoser.futacha.shared.util.compatPostSanitizedFileName
import com.valoser.futacha.shared.util.CappedByteArrayOutputStream

private val TOSHIAKI_NETWORK_INFO_ENDPOINTS = listOf(
    "https://ipinfo.io/hostname",
    "https://api.ipify.org"
)
private val TOSHIAKI_NETWORK_IDENTIFIER_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9.:-]{0,253}")
private const val TOSHIAKI_NETWORK_INFO_RESPONSE_MAX_BYTES = 1024

/**
 * The reference app asks its cache service for the public reverse-DNS name.
 * Do the same on demand instead of blocking the post screen; if the service
 * is unavailable, retain the platform-specific fallback text.
 */
internal suspend fun fetchCompatPostNetworkInfo(
    httpClient: FutachaHttp?,
    userAgent: String
): String {
    val hostname = TOSHIAKI_NETWORK_INFO_ENDPOINTS.firstNotNullOfOrNull { endpoint ->
        runSuspendCatchingPreservingCancellation {
            httpClient?.get(endpoint, listOf(HttpHeaders.UserAgent to userAgent)) {
                readBoundedHttpResponseText(it, BodyStatuses.SuccessOnly, TOSHIAKI_NETWORK_INFO_RESPONSE_MAX_BYTES)
            }?.trim()
                ?.takeIf { it.length <= 255 && TOSHIAKI_NETWORK_IDENTIFIER_REGEX.matches(it) }
        }.getOrNull()
    }
    val platformInfo = toshiakiPostNetworkInfo().removePrefix("回線情報: ").trim()
    return when {
        hostname != null && platformInfo.isNotBlank() && platformInfo != "取得できません" &&
            !platformInfo.equals(hostname, ignoreCase = true) ->
            "回線情報: $platformInfo ($hostname)"
        hostname != null -> "回線情報: $hostname"
        else -> "回線情報: $platformInfo"
    }
}


internal fun formatCompatPostDeviceInfo(
    appVersion: String,
    brand: String,
    model: String,
    platformVersion: String
): String = buildString {
    // Both reference app insert this application identity into the post.
    // It belongs only to the compatibility profile, so keep it out of the
    // normal Futacha UI without renaming it here.
    append("ふたば＠アプリ としあき(仮)")
    appVersion.trim().takeIf(String::isNotEmpty)?.let { append(' ').append(it) }
    val platform = listOf(brand.trim(), model.trim(), platformVersion.trim())
        .filter(String::isNotEmpty)
        .joinToString("/")
    if (platform.isNotEmpty()) append(' ').append(platform)
}

internal fun toshiakiPostAttachmentToolbarLabel(hasAttachment: Boolean): String =
    if (hasAttachment) "添付削除" else "添付画像"




internal data class ToshiakiDrawingPoint(val x: Float, val y: Float)

/**
 * A stroke's points as plain numbers (x, y, x, y, …). A drawing may hold 2,000,000 points: as objects in a list they took
 * several times the memory of their file, and a large kept drawing could not be opened again.
 */
internal class ToshiakiStrokePoints(private val xy: FloatArray) : AbstractList<ToshiakiDrawingPoint>(), RandomAccess {
    override val size: Int get() = xy.size / 2
    override fun get(index: Int): ToshiakiDrawingPoint = ToshiakiDrawingPoint(xy[index * 2], xy[index * 2 + 1])
    override fun equals(other: Any?): Boolean = if (other is ToshiakiStrokePoints) xy.contentEquals(other.xy) else super.equals(other)
    override fun hashCode(): Int = super.hashCode()

    companion object {
        fun of(points: List<ToshiakiDrawingPoint>): ToshiakiStrokePoints = ToshiakiStrokePoints(FloatArray(points.size * 2).also { xy ->
            points.forEachIndexed { index, point -> xy[index * 2] = point.x; xy[index * 2 + 1] = point.y }
        })
    }
}

internal data class ToshiakiDrawingStroke(
    val colorArgb: Int,
    val widthPx: Float,
    val points: List<ToshiakiDrawingPoint>
)

internal const val TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX = 344
internal const val TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX = 135
internal const val TOSHIAKI_DRAWING_BRUSH_PIXEL_SCALE = 3f
internal const val TOSHIAKI_DRAWING_MAIN_COLOR_ARGB: Long = 0xFF800000
internal const val TOSHIAKI_DRAWING_MAIN_SIZE = 6
internal const val TOSHIAKI_DRAWING_SUB_COLOR_ARGB: Long = 0xFFF0E0D6
internal const val TOSHIAKI_DRAWING_SUB_SIZE = 24
internal const val TOSHIAKI_DRAWING_MIN_SIZE = 1
internal const val TOSHIAKI_DRAWING_MAX_SIZE = 25

internal data class ToshiakiDrawingBrush(
    val colorArgb: Long,
    val logicalSize: Int
) {
    init {
        require(logicalSize in TOSHIAKI_DRAWING_MIN_SIZE..TOSHIAKI_DRAWING_MAX_SIZE)
    }

    val widthPx: Float get() = logicalSize * TOSHIAKI_DRAWING_BRUSH_PIXEL_SCALE
}

internal val toshiakiDrawingReferencePresets: List<Long> = listOf(
    0xFF000000, 0xFF808080, 0xFF800000, 0xFFF0E0D6,
    0xFFFFFFFF, 0xFFEC3323, 0xFFF8991D, 0xFFF6EB39,
    0xFF64AD3B, 0xFF0791CC, 0xFF7C3692, 0xFFF19EC2
)

internal fun toshiakiDrawingReferencePoint(point: ToshiakiDrawingPoint, canvasWidthPx: Int, canvasHeightPx: Int): ToshiakiDrawingPoint {
    require(canvasWidthPx > 0 && canvasHeightPx > 0) { "キャンバスを初期化できませんでした" }
    return ToshiakiDrawingPoint(
        point.x * TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX / canvasWidthPx,
        point.y * TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX / canvasHeightPx
    )
}

/** Fixed at pen-down: resizing must not change the width halfway through one stroke. */
internal fun toshiakiDrawingReferenceWidth(widthPx: Float, canvasWidthPx: Int, canvasHeightPx: Int): Float {
    require(canvasWidthPx > 0 && canvasHeightPx > 0) { "キャンバスを初期化できませんでした" }
    return widthPx * (TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX.toFloat() / canvasWidthPx +
        TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX.toFloat() / canvasHeightPx) / 2f
}

internal fun scaleCompatDrawingStrokesForReferencePng(
    strokes: List<ToshiakiDrawingStroke>,
    sourceWidthPx: Int,
    sourceHeightPx: Int
): List<ToshiakiDrawingStroke> {
    require(sourceWidthPx > 0 && sourceHeightPx > 0) { "キャンバスを初期化できませんでした" }
    val scaleX = TOSHIAKI_DRAWING_OUTPUT_WIDTH_PX.toFloat() / sourceWidthPx
    val scaleY = TOSHIAKI_DRAWING_OUTPUT_HEIGHT_PX.toFloat() / sourceHeightPx
    val widthScale = (scaleX + scaleY) / 2f
    return strokes.map { stroke ->
        stroke.copy(
            widthPx = (stroke.widthPx * widthScale).coerceAtLeast(1f),
            // The screen's strokes are in the picture's own space already: their points are not copied.
            points = if (scaleX == 1f && scaleY == 1f) stroke.points
            else stroke.points.map { point -> ToshiakiDrawingPoint(point.x * scaleX, point.y * scaleY) }
        )
    }
}

private const val TOSHIAKI_DRAWING_MAX_PIXELS = 16_000_000L
// Also the limits of the drawing kept for recovery (L69), so whatever comes back can be saved.
internal const val TOSHIAKI_DRAWING_MAX_STROKES = 100_000
internal const val TOSHIAKI_DRAWING_MAX_POINTS = 2_000_000L

/**
 * Whether a finished stroke of [newPoints] points still fits the limits a drawing can be saved with (L68): told as
 * the stroke ends, rather than only when the whole drawing is saved and fails.
 */
internal fun toshiakiDrawingStrokeFits(strokes: List<ToshiakiDrawingStroke>, newPoints: Int): Boolean {
    if (strokes.size + 1 > TOSHIAKI_DRAWING_MAX_STROKES) return false
    var points = newPoints.toLong()
    for (stroke in strokes) {
        points += stroke.points.size
        if (points > TOSHIAKI_DRAWING_MAX_POINTS) return false
    }
    return points <= TOSHIAKI_DRAWING_MAX_POINTS
}

/** How many points one more stroke may have; none left when the strokes are at their limit. */
internal fun toshiakiDrawingPointsLeft(strokes: List<ToshiakiDrawingStroke>): Long =
    if (strokes.size >= TOSHIAKI_DRAWING_MAX_STROKES) 0L
    else (TOSHIAKI_DRAWING_MAX_POINTS - strokes.sumOf { it.points.size.toLong() }).coerceAtLeast(0L)

internal const val TOSHIAKI_DRAWING_FULL_MESSAGE = "これ以上は描けません（線の数・点の数の上限です）"

internal fun validateCompatDrawingRender(
    strokes: List<ToshiakiDrawingStroke>,
    widthPx: Int,
    heightPx: Int
) {
    require(widthPx > 0 && heightPx > 0) { "キャンバスを初期化できませんでした" }
    require(widthPx.toLong() * heightPx.toLong() <= TOSHIAKI_DRAWING_MAX_PIXELS) {
        "キャンバスサイズが大きすぎます"
    }
    require(strokes.size <= TOSHIAKI_DRAWING_MAX_STROKES) { "描画データが大きすぎます" }
    var pointCount = 0L
    for (stroke in strokes) {
        pointCount += stroke.points.size.toLong()
        require(pointCount <= TOSHIAKI_DRAWING_MAX_POINTS) { "描画データが大きすぎます" }
    }
}








internal fun normalizeCompatSpeechResult(raw: String): String = raw
    .replace("開業", "\n")
    .replace("改行", "\n")
    .replace("、", "")
    .replace("。", "\n")
    .trimEnd()

internal fun appendCompatPostText(current: String, added: String): String {
    val normalized = added.trimEnd()
    if (normalized.isEmpty()) return current
    return if (current.isEmpty() || current.endsWith('\n')) current + normalized else "$current\n$normalized"
}

internal data class ToshiakiUpsUploadInitialFields(
    val comment: String,
    val deleteKey: String
)

/** Mirrors PostUpsUploadByUriDialogFragment in reference app. */
internal fun toshiakiUpsUploadInitialFields(storedDeleteKey: String): ToshiakiUpsUploadInitialFields =
    ToshiakiUpsUploadInitialFields(comment = "", deleteKey = storedDeleteKey)

internal fun toshiakiPostShiftJisByteCount(comment: String): Int {
    val crlf = comment
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace("\n", "\r\n")
    // The multipart sender escapes characters unavailable in Shift_JIS (including emoji)
    // as numeric character references before encoding. Count that actual wire payload so
    // the legacy 1000-byte warning does not under-report an emoji-heavy post.
    return shiftJisSanitizedByteCount(crlf)
}

internal fun toshiakiPostLineCount(comment: String, emptyIsOneLine: Boolean = true): Int {
    if (comment.isEmpty()) return if (emptyIsOneLine) 1 else 0
    return comment.replace("\r\n", "\n").replace('\r', '\n').count { it == '\n' } + 1
}

internal enum class ToshiakiPostAttachmentKind { IMAGE, VIDEO, UNSUPPORTED }

internal sealed interface ToshiakiPostAttachmentDecision {
    data object Accept : ToshiakiPostAttachmentDecision
    data object EmptyPayload : ToshiakiPostAttachmentDecision
    data object MissingFileName : ToshiakiPostAttachmentDecision
    data object UnsupportedExtension : ToshiakiPostAttachmentDecision
    data object OversizedVideo : ToshiakiPostAttachmentDecision
    data object AskImageCompression : ToshiakiPostAttachmentDecision
    /**
     * A still picture in a format the board does not take (img/b: WebP) where JPEG is taken: it is drawn again as
     * JPEG (transparency on white, an animation keeps its first frame) instead of being refused.
     */
    data object ConvertToJpeg : ToshiakiPostAttachmentDecision
}

internal fun toshiakiPostAttachmentDecisionMessage(
    decision: ToshiakiPostAttachmentDecision,
    fileName: String,
    maxBytes: Int
): String? = when (decision) {
    ToshiakiPostAttachmentDecision.Accept -> null
    ToshiakiPostAttachmentDecision.EmptyPayload -> "ファイルサイズが0です"
    ToshiakiPostAttachmentDecision.MissingFileName -> "ファイル名が不明です"
    ToshiakiPostAttachmentDecision.UnsupportedExtension ->
        "対応しないフォーマットです\n${toshiakiPostAttachmentExtension(fileName)}"
    ToshiakiPostAttachmentDecision.ConvertToJpeg ->
        "この板は${toshiakiPostAttachmentExtension(fileName).uppercase()}を添付できないため、JPEGに変換して添付します"
    ToshiakiPostAttachmentDecision.OversizedVideo,
    ToshiakiPostAttachmentDecision.AskImageCompression ->
        "ファイルサイズ超過です\n${toshiakiPostAttachmentLimitLabel(maxBytes)}まで"
}

internal fun toshiakiPostAttachmentLimitLabel(maxBytes: Int): String = when (maxBytes) {
    8_192_000 -> "8MB"
    3_072_000 -> "3MB"
    // あいもげ's limit counts in 1024s (20 MiB was told as 21MB).
    else -> if (maxBytes > 0 && maxBytes % 1_048_576 == 0) "${maxBytes / 1_048_576}MB" else "${(maxBytes.coerceAtLeast(1) + 1_023_999) / 1_024_000}MB"
}

private val TOSHIAKI_POST_IMAGE_EXTENSIONS = FUTABA_IMAGE_EXTENSIONS - "jpe"
private val TOSHIAKI_POST_VIDEO_EXTENSIONS = FUTABA_VIDEO_EXTENSIONS

/** A video only a board that lists it takes (あいもげ); Futaba's boards refuse it by their own lists. */
private const val AIMOGE_ONLY_VIDEO_EXTENSION = "mov"

internal fun toshiakiPostAttachmentExtension(fileName: String): String =
    fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()

/**
 * Some providers return an extension-less display name such as `1000012345`. The
 * extension decides acceptance (here and when the form is posted), so a real image
 * would be rejected as an unsupported format. Names that already carry an extension
 * are returned unchanged; otherwise it is supplied from the image's leading bytes.
 * Videos and unknown content are not guessed and keep their name.
 */
internal fun toshiakiPostAttachmentWithDetectedExtension(attachment: ImageData): ImageData {
    if (attachment.isHandwriting) return attachment
    val name = attachment.fileName
    if (name.isBlank() || toshiakiPostAttachmentExtension(name).isNotEmpty()) return attachment
    val extension = detectCompatPostImageFormat(attachment.bytes).extension ?: return attachment
    return attachment.copy(fileName = "${name.trimEnd('.')}.$extension")
}

internal fun toshiakiPostAttachmentKind(fileName: String): ToshiakiPostAttachmentKind {
    val extension = toshiakiPostAttachmentExtension(fileName)
    return when (extension) {
        in TOSHIAKI_POST_IMAGE_EXTENSIONS -> ToshiakiPostAttachmentKind.IMAGE
        in TOSHIAKI_POST_VIDEO_EXTENSIONS, AIMOGE_ONLY_VIDEO_EXTENSION -> ToshiakiPostAttachmentKind.VIDEO
        else -> ToshiakiPostAttachmentKind.UNSUPPORTED
    }
}

internal fun toshiakiPostAttachmentLimitBytes(boardUrl: String): Int =
    defaultBoardPostingCapabilities(boardUrl).maxFileSizeBytes.toInt()

internal fun decideCompatPostAttachment(
    attachment: ImageData,
    maxBytes: Int,
    supportedExtensions: Set<String> = TOSHIAKI_POST_IMAGE_EXTENSIONS + TOSHIAKI_POST_VIDEO_EXTENSIONS
): ToshiakiPostAttachmentDecision = when {
    attachment.bytes.isEmpty() -> ToshiakiPostAttachmentDecision.EmptyPayload
    attachment.fileName.isBlank() -> ToshiakiPostAttachmentDecision.MissingFileName
    toshiakiPostAttachmentExtension(attachment.fileName) !in supportedExtensions.map(String::lowercase) &&
        toshiakiPostAttachmentKind(attachment.fileName) == ToshiakiPostAttachmentKind.IMAGE &&
        supportedExtensions.any { it.equals("jpg", ignoreCase = true) } ->
        ToshiakiPostAttachmentDecision.ConvertToJpeg
    toshiakiPostAttachmentExtension(attachment.fileName) !in supportedExtensions.map(String::lowercase) ->
        ToshiakiPostAttachmentDecision.UnsupportedExtension
    toshiakiPostAttachmentKind(attachment.fileName) == ToshiakiPostAttachmentKind.UNSUPPORTED ->
        ToshiakiPostAttachmentDecision.UnsupportedExtension
    attachment.bytes.size <= maxBytes -> ToshiakiPostAttachmentDecision.Accept
    toshiakiPostAttachmentKind(attachment.fileName) == ToshiakiPostAttachmentKind.VIDEO ->
        ToshiakiPostAttachmentDecision.OversizedVideo
    else -> ToshiakiPostAttachmentDecision.AskImageCompression
}

private val toshiakiAndroidPreviewUnsafeFileNameRegex = Regex("[^A-Za-z0-9._-]")
private const val TOSHIAKI_ANDROID_PREVIEW_MAX_FILES = 16
private const val TOSHIAKI_ANDROID_PREVIEW_NAME_MAX_CHARS = 120
private const val TOSHIAKI_ANDROID_DRAWING_MAX_PNG_BYTES = 32 * 1024 * 1024

@Composable
internal fun rememberCompatSpeechRecognizer(
    onResult: (String) -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnError by rememberUpdatedState(onError)
    val launcher = rememberExperienceProfileActivityResultLauncher(
        com.valoser.futacha.shared.util.StartForOkResult()
    ) { data, _ ->
        // The recognizer is another app: a result that does not unparcel reads as nothing heard, not a crash.
        val candidate = runCatching { data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() }
            .getOrNull()
            .orEmpty()
        if (candidate.isNotBlank()) currentOnResult(candidate)
    }
    return rememberNewestCall { ->
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.JAPAN.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "コメントを入力")
        }
        try {
            // ALREADY_WAITING: the recognizer shows already; nothing of this screen was set.
            val _ = launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            currentOnError("音声入力を利用できません。Googleアプリをインストールしてください")
            val market = Intent(
                Intent.ACTION_VIEW,
                "market://details?id=com.google.android.googlequicksearchbox".toUri()
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val _ = runCatching { context.startActivity(market) }.recoverCatching {
                context.startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        "https://play.google.com/store/apps/details?id=com.google.android.googlequicksearchbox".toUri()
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}

@Volatile // set on the main thread at start, read from the threads that send
private var toshiakiPostApplicationContext: Context? = null

/** Supplies Android-only carrier context without exposing platform APIs to common code. */
fun initializeCompatPostPlatformContext(context: Context) {
    toshiakiPostApplicationContext = context.applicationContext
}

internal fun toshiakiPostNetworkInfo(): String = runCatching {
    val context = toshiakiPostApplicationContext
    val connectivity = context
        ?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val capabilities = connectivity?.activeNetwork?.let(connectivity::getNetworkCapabilities)
    val transport = when {
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "モバイル"
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "有線LAN"
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true -> "Bluetooth"
        capabilities != null -> "接続中"
        else -> null
    }
    val carrier = (context?.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)
        ?.networkOperatorName
        ?.trim()
        ?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
    // InetAddress.getLocalHost() is not a reliable network probe on Android:
    // many devices return an empty/loopback hostname even while cellular data
    // is fully usable.  The transport above is available without exposing an
    // IP address and is enough for the legacy post-form information row.
    val value = listOfNotNull(transport, carrier).distinct().joinToString(" / ")
    "回線情報: ${value.ifBlank { "取得できません" }}"
}.getOrElse { "回線情報: 取得できません" }

internal fun toshiakiPostDeviceInfo(appVersion: String): String = formatCompatPostDeviceInfo(
    appVersion = appVersion,
    brand = Build.BRAND,
    model = Build.MODEL,
    platformVersion = Build.VERSION.RELEASE
)

internal fun toshiakiPostImageAspectRatio(bytes: ByteArray): Float? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        (bounds.outWidth.toFloat() / bounds.outHeight.toFloat()).takeIf { it.isFinite() && it > 0f }
    } else {
        null
    }
}

/** Decodes the image using the platform decoder, then applies the reference pHash algorithm. */
internal suspend fun computeCompatImagePhashFromBytes(bytes: ByteArray): String? =
    withContext(Dispatchers.Default) {
        val bitmap = decodePictureForHash(bytes) ?: return@withContext null
        try { bitmap.pictureHash(0, 0, bitmap.width, bitmap.height) } finally { bitmap.recycle() }
    }

/** The hashes made for one picture-NG rule: the whole picture's (as everywhere) and those of its trimmed forms. */
internal class RegisteredPictureHashes(val whole: String, val trimmed: List<String>)

private const val TRIM_WORK_SIDE = 64
private val TRIM_PERCENTS = listOf(5, 10, 15)

/**
 * The picture is made small first (halved, so nothing is skipped over), then its hash is taken with 5, 10 and 15 % cut
 * off one side, two opposite sides or all four. A copy posted trimmed is near one of these while its hash is far from the
 * whole picture's. At most `MAX_COMPAT_NG_TRIMMED_HASHES`.
 */
internal suspend fun computeRegisteredPictureHashes(bytes: ByteArray): RegisteredPictureHashes? =
    withContext(Dispatchers.Default) {
        val bitmap = decodePictureForHash(bytes) ?: return@withContext null
        var small = bitmap
        try {
            val whole = bitmap.pictureHash(0, 0, bitmap.width, bitmap.height) ?: return@withContext null
            while (small.width >= TRIM_WORK_SIDE * 2 && small.height >= TRIM_WORK_SIDE * 2) {
                val half = small.scale(small.width / 2, small.height / 2, filter = true)
                if (small !== bitmap) small.recycle()
                small = half
            }
            val w = small.width
            val h = small.height
            val trimmed = TRIM_PERCENTS.flatMap { percent ->
                val x = w * percent / 100
                val y = h * percent / 100
                listOf(
                    small.pictureHash(x, 0, w - x, h), small.pictureHash(0, 0, w - x, h),
                    small.pictureHash(0, y, w, h - y), small.pictureHash(0, 0, w, h - y),
                    small.pictureHash(x, 0, w - 2 * x, h), small.pictureHash(0, y, w, h - 2 * y),
                    small.pictureHash(x, y, w - 2 * x, h - 2 * y)
                )
            }
            RegisteredPictureHashes(whole, (trimmed + small.pictureHash(0, 0, w, h)).filterNotNull().distinct() - whole)
        } finally {
            if (small !== bitmap) small.recycle()
            bitmap.recycle()
        }
    }

/** The hash of the part at ([x], [y]) of [width] × [height]. */
private fun Bitmap.pictureHash(x: Int, y: Int, width: Int, height: Int): String? {
    val whole = x == 0 && y == 0 && width == this.width && height == this.height
    val part = if (whole) this else Bitmap.createBitmap(this, x, y, width, height)
    try {
        val scaled = part.scale(ClassicImagePhash.SIZE, ClassicImagePhash.SIZE, filter = true)
        try {
            val pixels = IntArray(ClassicImagePhash.SIZE * ClassicImagePhash.SIZE)
            scaled.getPixels(pixels, 0, ClassicImagePhash.SIZE, 0, 0, ClassicImagePhash.SIZE, ClassicImagePhash.SIZE)
            return ClassicImagePhash.computeFromArgbPixels(pixels)
        } finally {
            if (scaled !== part) scaled.recycle()
        }
    } finally {
        if (part !== this) part.recycle()
    }
}

/** Decoded at a size its hash needs (at most 4 million pixels); null when it is no picture. The caller recycles it. */
private fun decodePictureForHash(bytes: ByteArray): Bitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (
        (bounds.outWidth.toLong() / sampleSize) *
            (bounds.outHeight.toLong() / sampleSize) > TOSHIAKI_PHASH_MAX_DECODE_PIXELS
    ) {
        sampleSize = (sampleSize * 2).coerceAtMost(1 shl 15)
        if (sampleSize == 1 shl 15) break
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    )
}

private const val TOSHIAKI_PHASH_MAX_DECODE_PIXELS = 4_000_000L

internal suspend fun renderCompatDrawingPng(
    strokes: List<ToshiakiDrawingStroke>,
    backgroundArgb: Int,
    widthPx: Int,
    heightPx: Int
): Result<ImageData> = withContext(Dispatchers.Default) {
    runCatching {
        validateCompatDrawingRender(strokes, widthPx, heightPx)
        val bitmap = createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = AndroidCanvas(bitmap)
            canvas.drawColor(backgroundArgb)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            strokes.forEach { stroke ->
                paint.color = stroke.colorArgb
                paint.strokeWidth = stroke.widthPx.coerceAtLeast(1f)
                if (stroke.points.size == 1) {
                    val point = stroke.points.single()
                    canvas.drawPoint(point.x, point.y, paint)
                } else {
                    for (index in 1 until stroke.points.size) {
                        val from = stroke.points[index - 1]
                        val to = stroke.points[index]
                        canvas.drawLine(from.x, from.y, to.x, to.y, paint)
                    }
                }
            }
            val output = CappedByteArrayOutputStream(TOSHIAKI_ANDROID_DRAWING_MAX_PNG_BYTES)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "手書き画像を保存できませんでした" }
            val encoded = output.toByteArrayOrNull() ?: error("手書き画像が大きすぎます")
            ImageData(
                bytes = encoded,
                fileName = "tegaki-${System.currentTimeMillis()}.png",
                isHandwriting = true
            )
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}

@Composable
internal fun ToshiakiDrawingLandscapeEffect() {
    val context = LocalContext.current
    val activity = context.findCompatPostActivity() ?: return
    DisposableEffect(activity) {
        val previous = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity.requestedOrientation = previous }
    }
}

@Composable
internal fun rememberCompatVideoAttachmentPreviewLauncher(
    onError: (String) -> Unit
): (ImageData) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnError by rememberUpdatedState(onError)
    return rememberNewestCall { attachment ->
        scope.launch {
            runSuspendCatchingPreservingCancellation {
                val target = withContext(Dispatchers.IO) {
                    writeCompatPreviewFile(File(context.cacheDir, "compat_post_preview"), attachment.fileName, attachment.bytes)
                }
                val uri = futachaShareUri(context, target)
                val mime = videoPreviewMimeType(target.name)
                context.startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }.onFailure { currentOnError("動画を開けませんでした: ${it.message.orEmpty()}") }
        }
    }
}

/**
 * The name a previewed video goes to the player under: the attachment's own name made safe (ASCII only), at most
 * [TOSHIAKI_ANDROID_PREVIEW_NAME_MAX_CHARS] long, its extension kept when it is one the player is told the type of.
 * Before, the whole name was cut to 120 units and a long one lost its extension, so the player was given another type.
 */
internal fun videoPreviewFileName(original: String): String {
    val safe = original.replace(toshiakiAndroidPreviewUnsafeFileNameRegex, "_").ifBlank { "video.bin" }
    val extension = safe.substringAfterLast('.', missingDelimiterValue = "")
    if (extension.lowercase() !in COMPAT_PREVIEW_VIDEO_TYPES || safe.length == extension.length + 1) {
        return safe.cutText(TOSHIAKI_ANDROID_PREVIEW_NAME_MAX_CHARS)
    }
    val base = safe.removeSuffix(".$extension")
    return base.cutText(TOSHIAKI_ANDROID_PREVIEW_NAME_MAX_CHARS - extension.length - 1) + "." + extension
}

/** The type the player is told for a preview's name. */
internal fun videoPreviewMimeType(name: String): String =
    COMPAT_PREVIEW_VIDEO_TYPES[name.substringAfterLast('.', missingDelimiterValue = "").lowercase()] ?: "video/*"

private val COMPAT_PREVIEW_VIDEO_TYPES = mapOf("webm" to "video/webm", "mp4" to "video/mp4", "mov" to "video/quicktime")

/**
 * Writes one preview of [bytes] and gives the file the player is handed: each preview in a folder of its own, written
 * under a hidden name and named once complete, so a second preview of the same video never truncates the file a
 * player is still reading (before, both went to one name made from the bytes' hash, written over in place). The
 * previews past the newest [TOSHIAKI_ANDROID_PREVIEW_MAX_FILES] are removed, the earlier versions' loose files too.
 */
internal fun writeCompatPreviewFile(previewDirectory: File, originalName: String, bytes: ByteArray): File {
    if (!previewDirectory.exists() && !previewDirectory.mkdirs() && !previewDirectory.isDirectory) {
        error("動画の一時保存先を作成できませんでした")
    }
    val folder = File(previewDirectory, java.util.UUID.randomUUID().toString())
    check(folder.mkdir()) { "動画の一時保存先を作成できませんでした" }
    val writing = File(folder, ".writing")
    val target = File(folder, videoPreviewFileName(originalName))
    try {
        writing.writeBytes(bytes)
        check(writing.renameTo(target)) { "動画の一時ファイルを作成できませんでした" }
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any write failure, thrown on as it was
        // Nothing half written is left: the folder is this preview's own.
        val _ = folder.deleteRecursively() // a leftover is removed with the oldest previews later
        throw failure
    }
    pruneCompatAndroidPreviewFiles(previewDirectory, folder)
    return target
}

private fun pruneCompatAndroidPreviewFiles(directory: File, active: File) {
    directory.listFiles()
        ?.asSequence()
        ?.filter { it != active }
        ?.sortedByDescending(File::lastModified)
        ?.drop(TOSHIAKI_ANDROID_PREVIEW_MAX_FILES - 1)
        ?.forEach { stale -> val _ = stale.deleteRecursively() } // the oldest previews: a leftover is tried again next time
}

@Composable
internal fun ToshiakiPostImePolicyEffect() {
    val context = LocalContext.current
    val activity = context.findCompatPostActivity() ?: return
    DisposableEffect(activity) {
        val originalMode = activity.window.attributes.softInputMode
        val resizedMode = (originalMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        activity.window.setSoftInputMode(resizedMode)
        onDispose {
            // Window#setSoftInputMode(0) clears its explicit-mode marker but
            // leaves LayoutParams.softInputMode unchanged. Most hosts enter
            // with UNSPECIFIED (0), so using that API to restore kept
            // ADJUST_RESIZE active after the post screen had closed.
            val restoredAttributes = activity.window.attributes
            restoredAttributes.softInputMode = originalMode
            activity.window.attributes = restoredAttributes
        }
    }
}

private tailrec fun Context.findCompatPostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findCompatPostActivity()
    else -> null
}


/** aimg seq46: true where [ToshiakiDrawingLandscapeEffect] really turns the screen (Android). */
internal val toshiakiCanForceLandscape: Boolean = true

/** aimg seq46: turns the screen landscape while composed (the viewer's 90° video button). */
@Composable
internal fun ToshiakiVideoLandscapeEffect() = ToshiakiDrawingLandscapeEffect()
