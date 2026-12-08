package com.valoser.futacha.shared.ui.image

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.valoser.futacha.shared.ui.compat.detectCompatPostImageFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.concurrent.Volatile

/** Puts copied images on the system clipboard as a FileProvider URI (cache/clipboard_images/, one file kept). */
object AndroidImageClipboard {
    @Volatile
    internal var appContext: Context? = null

    /** Called in Application.onCreate. */
    fun install(context: Context) { appContext = context.applicationContext ?: context }

    internal const val DIRECTORY = "clipboard_images"

    /**
     * Writes [bytes] as the only file in the directory and returns it. The new file is written first and the
     * earlier ones are deleted only after that (audit 61: a failed write, e.g. a full disk, left the clipboard
     * pointing at a deleted file).
     */
    internal fun writeClipboardFile(
        cacheDir: File,
        bytes: ByteArray,
        write: (File, ByteArray) -> Unit = { file, data -> file.writeBytes(data) }
    ): File {
        require(bytes.isNotEmpty() && bytes.size <= 32 * 1024 * 1024) { "コピーする画像が大きすぎます" }
        val format = detectCompatPostImageFormat(bytes)
        // GIF is copied as the file itself (image/gif), so the animation is kept (Phase 9 follow-up).
        val extension = format.extension ?: error("画像ではないためコピーできません")
        val directory = File(cacheDir, DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs()) error("画像の一時保存先を作成できませんでした")
        val file = File(directory, "${UUID.randomUUID()}.$extension")
        try {
            write(file, bytes)
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
        directory.listFiles()?.forEach { if (it != file) it.delete() }
        return file
    }

    /** One copy at a time: the file write, the clip and the cleanup of one copy never interleave with another. */
    internal val copyLock = Mutex()

    internal fun mimeTypeFor(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; "jpg", "jpeg" -> "image/jpeg"
        else -> "image/*"
    }
}

internal suspend fun copyImageBytesToClipboard(bytes: ByteArray) = AndroidImageClipboard.copyLock.withLock {
    val context = checkNotNull(AndroidImageClipboard.appContext) { "画像のコピーはこの環境では利用できません" }
    val file = withContext(Dispatchers.IO) { AndroidImageClipboard.writeClipboardFile(context.cacheDir, bytes) }
    val uri = com.valoser.futacha.shared.ui.compat.futachaShareUri(context, file)
    val clip = ClipData("image", arrayOf(AndroidImageClipboard.mimeTypeFor(file)), ClipData.Item(uri))
    withContext(Dispatchers.Main) {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: error("クリップボードを使えません")
        manager.setPrimaryClip(clip)
    }
}
