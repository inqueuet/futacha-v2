package com.valoser.futacha.shared.util

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.ui.compat.COMPAT_POST_PICKER_MAX_BYTES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads only on an explicit paste action; never observes clipboard contents in the background. */
@Composable
internal fun rememberClipboardImageReader(): suspend () -> ImageData {
    val context = LocalContext.current
    return remember(context) { { readClipboardImage(context) } }
}

internal suspend fun readClipboardImage(context: Context): ImageData {
    val uris = withContext(Dispatchers.Main.immediate) {
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        (0 until (clip?.itemCount ?: 0)).mapNotNull { index ->
            clip?.getItemAt(index)?.uri?.takeIf { it.scheme == "content" }
        }
    }
    if (uris.isEmpty()) error("コピーされた画像がありません。画像そのものをコピーしてから貼り付けてください")
    return withContext(Dispatchers.IO) {
        // Every item with an address is a candidate, pictures first (audit 62); the first that reads as one wins.
        val types = uris.map { uri -> runCatching { context.contentResolver.getType(uri) }.getOrNull() }
        var firstFailure: Exception? = null
        for (index in clipboardImageCandidateOrder(types)) {
            try {
                val image = readImageDataFromUri(context, uris[index], COMPAT_POST_PICKER_MAX_BYTES)
                    ?: error("画像を読み込めませんでした。32MB以下の画像をもう一度コピーしてください")
                return@withContext clipboardImageData(image.bytes)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = failure
            }
        }
        throw checkNotNull(firstFailure)
    }
}
