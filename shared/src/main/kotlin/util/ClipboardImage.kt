package com.valoser.futacha.shared.util

import androidx.compose.runtime.*
import com.valoser.futacha.shared.ui.compat.COMPAT_POST_PICKER_MAX_BYTES
import com.valoser.futacha.shared.ui.compat.detectCompatPostImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch


internal fun clipboardImageData(bytes: ByteArray): ImageData {
    require(bytes.isNotEmpty() && bytes.size.toLong() <= COMPAT_POST_PICKER_MAX_BYTES) {
        "画像を読み込めませんでした。32MB以下の画像をコピーしてください"
    }
    val extension = detectCompatPostImageFormat(bytes).extension
        ?: error("コピーされた内容は対応する画像ではありません。画像そのものをコピーしてください")
    return ImageData(bytes, "clipboard.$extension")
}

/**
 * The order to try the clipboard's items in, by their MIME types (audit 62: only the first item with an address was
 * tried, so text copied with a picture hid the picture). Pictures first, then items of unknown type, then the rest;
 * each is still checked by its bytes.
 */
internal fun clipboardImageCandidateOrder(types: List<String?>): List<Int> =
    types.indices.sortedBy { index ->
        val type = types[index]?.lowercase()
        when {
            type == null -> 1
            type.startsWith("image/") -> 0
            else -> 2
        }
    }

internal class ClipboardImagePasteState {
    var busy by mutableStateOf(false)
        internal set
    var paste: () -> Unit = {}
        internal set
}

@Composable
internal fun rememberClipboardImagePaste(
    onImage: (ImageData) -> Unit,
    onError: (String) -> Unit
): ClipboardImagePasteState {
    val reader = rememberClipboardImageReader()
    val scope = rememberCoroutineScope()
    val currentImage by rememberUpdatedState(onImage)
    val currentError by rememberUpdatedState(onError)
    val state = remember { ClipboardImagePasteState() }
    state.paste = {
        if (!state.busy) {
            state.busy = true
            scope.launch {
                try { currentImage(reader()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { currentError(failure.message ?: "画像を貼り付けられませんでした") }
                finally { state.busy = false }
            }
        }
    }
    return state
}
