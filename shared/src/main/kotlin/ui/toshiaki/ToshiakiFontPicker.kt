package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.rememberNewestCall
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.ResultLaunch
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.readBytesWithin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private const val MAX_CUSTOM_FONT_BYTES = 16L * 1024L * 1024L

@Composable
internal fun rememberCompatFontPickerLauncher(
    onSelected: (ImageData, SharedFontChange) -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnSelected = rememberUpdatedState(onSelected)
    val currentOnError = rememberUpdatedState(onError)
    val reads = androidx.compose.runtime.remember(scope) { com.valoser.futacha.shared.util.LatestPickedRead(scope) }
    // The change this pick is, numbered as the picker opens (a リセット pressed while the font is read comes after it), and
    // carried as the launch's purpose: a screen made again under the picker still knows it (2026-12-15).
    val launcher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        ActivityResultContracts.OpenDocument()
    ) { uri, _, purpose ->
        uri ?: return@rememberPurposeResultLauncher
        val change = decodeSharedFontChange(purpose)
        if (change == null) {
            currentOnError.value(com.valoser.futacha.shared.ui.picker.POST_FORM_PICK_LOST)
            return@rememberPurposeResultLauncher
        }
        reads.start { isLatest ->
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                // On a worker of its own: a newer pick or a screen closing stops the other app's query and read
                // instead of waiting on them (OutsideDocuments).
                val bytes = com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_DOCUMENT_WAIT) { runInterruptible {
                    val name = query(context.contentResolver, uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)) { cursor ->
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
                    }.orEmpty().ifBlank { "font.ttf" }
                    val data = read(context.contentResolver, uri) { input ->
                        // Through the shared bounded read (pieces, the memory left asked for each one, a stream
                        // giving nothing ends), not a buffer of its own that grew and copied itself.
                        try {
                            input.readBytesWithin(MAX_CUSTOM_FONT_BYTES, "font")
                        } catch (_: com.valoser.futacha.shared.util.ReadLimitExceededException) {
                            error("フォントファイルが大きすぎます（上限16MB）")
                        }
                    }
                        ?: error("フォントを読み込めませんでした")
                    name to data
                } }.getOrThrow()
                ImageData(bytes.second, bytes.first, isHandwriting = false)
            }.onSuccess { if (isLatest()) currentOnSelected.value(it, change) }
                .onFailure { if (isLatest()) currentOnError.value(it.message ?: "フォントを読み込めませんでした") }
        }
    }
    return rememberNewestCall pick@{ ->
        // A picker of this launcher shows already: no new change is asked for (it would make that pick stale).
        if (launcher.waiting) return@pick
        reads.cancel()
        val change = newSharedFontChange()
        com.valoser.futacha.shared.mode.launchPickerOrReport(currentOnError.value) {
            val types = arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream")
            when (launcher.launch(types, purpose = encodeSharedFontChange(change))) {
                ResultLaunch.STARTED -> Unit
                // Not on the main thread between the check above and here: nothing to undo.
                ResultLaunch.ALREADY_WAITING -> Unit
            }
        }
    }
}
