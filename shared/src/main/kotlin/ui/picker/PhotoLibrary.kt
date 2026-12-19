package com.valoser.futacha.shared.ui.picker

import androidx.core.net.toUri
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.concurrent.Volatile

/**
 * Gallery saves through MediaStore (API 29+, no permission). On API 26-28 the gallery save is not offered and
 * every mode goes straight to "save as a file" (Phase 9 decision H), so no storage permission is declared.
 */
object AndroidPhotoLibrary {
    @Volatile
    internal var appContext: Context? = null

    /** Called in Application.onCreate. */
    fun install(context: Context) { appContext = context.applicationContext ?: context }

    internal fun isAvailable(sdkInt: Int = Build.VERSION.SDK_INT, context: Context? = appContext): Boolean =
        sdkInt >= Build.VERSION_CODES.Q && context != null

    internal const val IMAGE_DIRECTORY = "Pictures/futacha"
    internal const val VIDEO_DIRECTORY = "Movies/futacha"

    internal fun mimeTypeFor(name: String, video: Boolean): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        val known = when (extension) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
            "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mov" -> "video/quicktime"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        }
        return known ?: if (video) "video/*" else "image/*"
    }

    /**
     * The gallery name for a content:// source, whose last segment often has no extension: the
     * provider's [resolvedType] supplies it, else a default the gallery accepts (audit 1).
     */
    internal fun contentDisplayName(lastSegment: String?, resolvedType: String?, video: Boolean): String {
        val base = lastSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "futacha"
        val hasKnownExtension = mimeTypeFor(base, video).let { it != "image/*" && it != "video/*" } &&
            base.contains('.')
        if (hasKnownExtension) return base
        val kind = if (video) "video/" else "image/"
        val extension = resolvedType?.lowercase()?.takeIf { it.startsWith(kind) }?.let { type ->
            when (type) {
                "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"
                "video/mp4" -> "mp4"; "video/webm" -> "webm"; "video/quicktime" -> "mov"
                else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
            }
        } ?: if (video) "mp4" else "jpg"
        return "$base.$extension"
    }

    /** The gallery name for a local file: same extension rule as [contentDisplayName], typed by its bytes (audit 2). */
    internal fun fileDisplayName(file: File, video: Boolean): String {
        val sniffed = if (video) null else runCatching {
            val head = ByteArray(32).let { buffer -> buffer.copyOf(file.inputStream().use { it.read(buffer) }.coerceAtLeast(0)) }
            com.valoser.futacha.shared.util.detectCompatPostImageFormat(head).extension
                ?.let { if (it == "jpg") "image/jpeg" else "image/$it" }
        }.getOrNull()
        return contentDisplayName(file.name, sniffed, video)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun pendingValues(displayName: String, video: Boolean): ContentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeFor(displayName, video))
        put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) VIDEO_DIRECTORY else IMAGE_DIRECTORY)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }

    /** Writes [source] as a pending row, then publishes it; a failed write removes the row. */
    /** A picture's bytes and the size its source told (null when it told none). */
    internal class Source(val input: InputStream, val knownBytes: Long?)

    /**
     * Writes [source] as a pending row, then publishes it; a failed write removes the row. A picture is never empty, and
     * one shorter than its source told is not published ([copyCounted]).
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun insert(resolver: ContentResolver, displayName: String, video: Boolean, source: () -> Source): Uri {
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = resolver.insert(collection, pendingValues(displayName, video)) ?: error("写真に保存できませんでした")
        try {
            val picture = source()
            picture.input.use { input ->
                (resolver.openOutputStream(uri) ?: error("写真に保存できませんでした")).use {
                    try {
                        val _ = com.valoser.futacha.shared.util.copyCounted(
                            input, it, com.valoser.futacha.shared.util.CopyExpectation(picture.knownBytes, emptyIsWhole = false)
                        )
                    } catch (short: com.valoser.futacha.shared.util.ShortCopyException) {
                        // Shown to the person as it is (the save's message).
                        throw com.valoser.futacha.shared.util.ShortCopyException("写真に保存できませんでした（ファイルが空か、途中で切れています）")
                            .apply { initCause(short) }
                    }
                }
            }
            // Audit 74: a publish that changed no row left the picture pending (hidden, and removed by the system
            // later) while the save was reported as done.
            val published = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            check(published > 0) { "写真に保存できませんでした" }
            return uri
        } catch (e: Throwable) {
            val _ = runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}

internal fun photoLibrarySaveAvailable(): Boolean = AndroidPhotoLibrary.isAvailable()

/** No permission is needed on API 29+, the only versions that offer the gallery save. */
internal suspend fun requestPhotoLibraryAddPermission() {
    check(photoLibrarySaveAvailable()) { "写真への保存はこの端末では利用できません" }
}

internal suspend fun saveFileToPhotoLibrary(path: String, video: Boolean) {
    val context = checkNotNull(AndroidPhotoLibrary.appContext) { "写真への保存はこの環境では利用できません" }
    check(photoLibrarySaveAvailable()) { "写真への保存はこの端末では利用できません" }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) error("写真への保存はこの端末では利用できません")
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        if (path.startsWith("content://")) {
            val uri = path.toUri()
            val name = AndroidPhotoLibrary.contentDisplayName(
                uri.lastPathSegment,
                com.valoser.futacha.shared.util.outsideType(resolver, uri),
                video
            )
            // The copy ends before the caller goes on; a cancel still stops the other app's open and ends the read by
            // closing the stream (OutsideDocuments).
            com.valoser.futacha.shared.util.outsideWork {
                AndroidPhotoLibrary.insert(resolver, name, video) {
                    val asset = openAsset(resolver, uri) ?: error("保存したファイルが見つかりません")
                    AndroidPhotoLibrary.Source(asset.createInputStream(), asset.length.takeIf { it >= 0 })
                }
            }.getOrThrow()
        } else {
            val file = File(path)
            AndroidPhotoLibrary.insert(resolver, AndroidPhotoLibrary.fileDisplayName(file, video), video) {
                val size = file.length()
                AndroidPhotoLibrary.Source(file.inputStream(), size)
            }
        }
    }
}
