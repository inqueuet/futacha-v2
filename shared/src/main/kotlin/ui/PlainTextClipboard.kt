package com.valoser.futacha.shared.ui

import android.content.ClipData
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** Label Compose's former ClipboardManager.setText used for plain text. */
internal const val PLAIN_TEXT_CLIP_LABEL = "plain text"

internal suspend fun Clipboard.setPlainText(text: String) {
    setClipEntry(ClipEntry(ClipData.newPlainText(PLAIN_TEXT_CLIP_LABEL, text)))
}

internal suspend fun Clipboard.getPlainText(): String? =
    getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

/**
 * Copies plain text through [LocalClipboard] from click handlers: the copy runs in the composition's scope,
 * and [afterCopy] (a notice, a "copied" flag) runs once the copy finished.
 */
@Stable
internal class PlainTextClipboard(private val clipboard: Clipboard, private val scope: CoroutineScope) {
    fun setText(text: String, afterCopy: () -> Unit = {}) {
        // Undispatched: the copy starts at the click, before any state change the caller makes next can leave the composition.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // NAV-10: the system can refuse the copy (TransactionTooLargeException for very long text, a
            // SecurityException in a managed profile). It is logged, not a crash, and nothing says it was copied.
            try {
                clipboard.setPlainText(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("PlainTextClipboard", "Copy to the clipboard failed (${text.length} chars): $failure")
                return@launch
            }
            afterCopy()
        }
    }
}

@Composable
internal fun rememberPlainTextClipboard(): PlainTextClipboard {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return remember(clipboard, scope) { PlainTextClipboard(clipboard, scope) }
}
