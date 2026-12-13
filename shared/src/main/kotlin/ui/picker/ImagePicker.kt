package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.util.OutsideCall
import com.valoser.futacha.shared.util.outsideCall
import com.valoser.futacha.shared.util.readBytesWithin
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.MAX_PICKED_IMAGE_BYTES
import com.valoser.futacha.shared.util.isPickedImagePayloadSizeValid

private const val IMAGE_PICKER_READ_TIMEOUT_MILLIS = 30_000L

suspend fun readImageDataFromUri(
    context: Context,
    uri: Uri,
    maxBytes: Long = MAX_PICKED_IMAGE_BYTES,
    timeoutMillis: Long = IMAGE_PICKER_READ_TIMEOUT_MILLIS,
): ImageData? {
    if (maxBytes <= 0L || maxBytes > Int.MAX_VALUE.toLong()) {
        Logger.w("ImagePicker", "Invalid picker byte limit: $maxBytes")
        return null
    }
    // The limit holds for the whole read, the other app's answers included: the queries and the open used to run on
    // the waiting coroutine, where the timeout could not stop them (OutsideDocuments).
    return withTimeoutOrNull(timeoutMillis) {
        outsideCall { runInterruptible { readPickedImage(context, uri, maxBytes) } }.getOrElse {
            Logger.w("ImagePicker", "Could not read the picked image: ${it.javaClass.simpleName}")
            null
        }
    } ?: run {
        Logger.w("ImagePicker", "Timed out reading image data from URI: $uri")
        null
    }
}

private fun OutsideCall.readPickedImage(
    context: Context,
    uri: Uri,
    maxFileSize: Long
): ImageData? {
    return try {
        // FIX: 画像サイズを事前にチェック
        val fileSize = query(context.contentResolver, uri, arrayOf(android.provider.OpenableColumns.SIZE)) { cursor ->
            if (cursor.moveToFirst()) {
                val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
            } else -1L
        } ?: -1L

        // FIX: fileSizeが不明(-1)の場合は実際に読み込んでサイズをチェック
        if (fileSize > 0 && fileSize > maxFileSize) {
            Logger.w("ImagePicker", "Image file too large: ${fileSize / 1024}KB (max: ${maxFileSize / 1024}KB)")
            return null
        }

        if (fileSize == -1L) {
            Logger.w("ImagePicker", "Unable to determine file size beforehand, will check after reading")
        }

        // Through the shared bounded read: a told size is read into one array of that size (no extra copy); an unknown
        // one in pieces, the memory left asked for each. A stream giving nothing ends.
        val bytes = try {
            read(context.contentResolver, uri) { inputStream ->
                inputStream.readBytesWithin(maxFileSize, "picked image", fileSize.takeIf { it in 1..maxFileSize })
            }
        } catch (tooLarge: com.valoser.futacha.shared.util.ReadLimitExceededException) {
            Logger.w("ImagePicker", "Image file exceeded size limit during read: ${tooLarge.message}")
            return null
        } ?: run {
            Logger.w("ImagePicker", "Failed to open InputStream for URI: $uri")
            return null
        }
        if (fileSize in 1..maxFileSize && bytes.size.toLong() != fileSize) {
            Logger.w("ImagePicker", "Attachment length differs from provider metadata")
            return null
        }

        // FIX: 最終サイズチェック
        if (!isPickedImagePayloadSizeValid(bytes.size.toLong(), maxFileSize)) {
            Logger.w("ImagePicker", "Image file too large after reading: ${bytes.size / 1024}KB")
            return null
        }

        // Fix: Use projection to query only the column we need, instead of all columns
        val projection = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
        val fileName = query(context.contentResolver, uri, projection) { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) cursor.getString(nameIndex) else null
            } else null
        }?.takeIf { it.isNotBlank() } ?: run {
            val extension = android.webkit.MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(context.contentResolver.getType(uri).orEmpty())
            if (extension.isNullOrBlank()) "attachment" else "attachment.$extension"
        }

        Logger.d("ImagePicker", "Successfully read image: $fileName (${bytes.size / 1024}KB)")
        // Extension-less display names (e.g. "1000012345") would otherwise be rejected as
        // an unsupported format even when the content is a JPEG/PNG/GIF/WebP.
        com.valoser.futacha.shared.ui.toshiaki.toshiakiPostAttachmentWithDetectedExtension(ImageData(bytes, fileName))
    } catch (e: InterruptedException) {
        throw e
    } catch (e: android.os.OperationCanceledException) {
        // The caller was cancelled (a timeout or a newer pick) and told the provider to stop.
        throw e
    } catch (e: Exception) {
        // FIX: 適切なログ記録とエラーハンドリング
        when (e) {
            is java.io.FileNotFoundException -> {
                Logger.e("ImagePicker", "File not found for URI: $uri", e)
            }
            is SecurityException -> {
                Logger.e("ImagePicker", "Permission denied to access URI: $uri", e)
            }
            else -> {
                Logger.e("ImagePicker", "Failed to read image data from URI: $uri", e)
            }
        }
        null
    } catch (e: OutOfMemoryError) {
        Logger.e("ImagePicker", "Out of memory reading image from URI: $uri", e)
        null
    }
}
