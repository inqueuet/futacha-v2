package com.valoser.futacha.shared.ui.picker


import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import androidx.compose.runtime.*
import com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.util.ImageData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
internal fun clipboardImageData(bytes: ByteArray): ImageData {
    require(bytes.isNotEmpty() && bytes.size.toLong() <= POST_ATTACHMENT_MAX_BYTES) {
        "画像を読み込めませんでした。32MB以下の画像をコピーしてください"
    }
    val extension = detectCompatPostImageFormat(bytes).extension
        ?: error("コピーされた内容は対応する画像ではありません。画像そのものをコピーしてください")
    return ImageData(bytes, "clipboard.$extension", isHandwriting = false)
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

/**
 * A post form's paste: the change of its attachment is asked for as 「貼り付け」 is pressed, the clipboard is read as that
 * change (counted in [PostFormWork.isWorking]), and [onImage] runs inside it with its request, for the form to commit
 * through [PostFormWork.commitNow]. A change asked for since (another pick, a shared picture, a removal, a reset) drops
 * the pasted picture: a shared picture taken while the clipboard was read was replaced by the slower paste before.
 */
@Composable
internal fun rememberPostClipboardPaste(
    work: PostFormWork,
    onImage: suspend (ImageData, com.valoser.futacha.shared.util.ChangeRequest<PostFormSlot>) -> Unit,
    onError: (String) -> Unit
): ClipboardImagePasteState {
    val reader = rememberClipboardImageReader()
    val scope = rememberCoroutineScope()
    val currentImage by rememberUpdatedState(onImage)
    val currentError by rememberUpdatedState(onError)
    val state = remember(work) { ClipboardImagePasteState() }
    state.paste = {
        if (!state.busy) {
            val request = work.ask()
            val job = work.start(scope, request) {
                try {
                    val image = reader()
                    if (work.isLatest(request)) currentImage(image, request)
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { if (work.isLatest(request)) currentError(failure.message ?: "画像を貼り付けられませんでした") }
            }
            if (job != null) {
                state.busy = true
                job.invokeOnCompletion { state.busy = false }
            }
        }
    }
    return state
}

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
        // Every item with an address is a candidate, pictures first; the first that reads as one wins. The types are asked
        // all at once, each on a worker of its own within one limit: an app that does not answer for one item no longer
        // holds the others, and its item counts as of no known type.
        val types = kotlinx.coroutines.coroutineScope {
            uris.map { uri -> async { com.valoser.futacha.shared.util.outsideType(context.contentResolver, uri) } }.awaitAll()
        }
        var firstFailure: Exception? = null
        for (index in clipboardImageCandidateOrder(types)) {
            try {
                val image = readImageDataFromUri(context, uris[index], POST_ATTACHMENT_MAX_BYTES)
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
