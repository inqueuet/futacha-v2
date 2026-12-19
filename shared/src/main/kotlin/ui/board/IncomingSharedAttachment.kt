package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.Row
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** One bounded, transient attachment. It is offered in the editor and never submitted automatically. */
object IncomingSharedAttachment {
    private val state = MutableStateFlow<ImageData?>(null)
    val pending = state.asStateFlow()
    fun offer(image: ImageData) { require(image.bytes.size in 1..32_000_000); state.value = image }
    fun consume(image: ImageData): Boolean = state.compareAndSet(image, null)

    /** A consumed [image] the form did not take is offered again, unless another share came meanwhile (G17). */
    internal fun putBack(image: ImageData) { val _ = state.compareAndSet(null, image) }

    /**
     * External review 12-07: a later share that could not be read (over 32 MB, not a picture) left the earlier one
     * offered, and 「共有された画像を添付」 then attached that earlier picture. The latest share decides: what it could not
     * give, nothing is offered. True when an earlier picture was taken back.
     */
    fun withdrawAfterFailedShare(): Boolean = state.getAndUpdate { null } != null

    /**
     * Takes in one share and returns the message to show. Nothing happens until the app is shown unlocked
     * ([untilShownUnlocked]): a share that came under the lock is not read, nor does it take back the picture offered
     * before, until the person unlocked (a newer share meanwhile cancels the waiting one). Then the earlier picture is
     * taken back as soon as the new share starts loading (audit 2026-12-08 G18: it could still be attached while a slow
     * share loaded, then the new one replaced it); [allowed] and [read] run after that.
     */
    suspend fun receive(
        untilShownUnlocked: suspend () -> Unit,
        allowed: suspend () -> Boolean,
        read: suspend () -> ImageData?,
    ): String {
        untilShownUnlocked()
        val withdrew = withdrawAfterFailedShare()
        if (!allowed()) return failedShareMessage(SHARE_NOT_MEDIA_MESSAGE, withdrew)
        val image = read() ?: return failedShareMessage(SHARE_UNREADABLE_MESSAGE, withdrew)
        offer(image)
        return SHARE_RECEIVED_MESSAGE
    }

    internal const val SHARE_NOT_MEDIA_MESSAGE = "共有されたファイルは画像・動画ではありません"
    internal const val SHARE_UNREADABLE_MESSAGE = "共有された画像を読み込めませんでした（上限32MB）"
    internal const val SHARE_RECEIVED_MESSAGE = "書き込み画面で「共有された画像を添付」を選んでください"

    /** The message of a share that could not be read, telling when an earlier picture was taken back too. */
    fun failedShareMessage(reason: String, withdrew: Boolean): String =
        if (withdrew) "$reason。前に共有された画像も取り消しました" else reason
}

internal const val INCOMING_SHARED_ATTACH_LABEL = "共有された画像を添付"

/** Longest file name the button shows whole; a longer one keeps its start, its end and its extension. */
internal const val INCOMING_SHARED_NAME_MAX = 24

/**
 * Owner 2026-12-08: the button says which picture it attaches. A long name is cut in the middle (the extension stays,
 * so 「…_0123.jpg」 still tells the picture apart); counted in code points so an emoji is never split.
 */
internal fun shortenSharedFileName(name: String, max: Int = INCOMING_SHARED_NAME_MAX): String {
    val trimmed = name.trim()
    val points = trimmed.codePoints().toArray()
    if (points.size <= max) return trimmed
    fun text(range: IntArray) = String(range, 0, range.size)
    val dot = trimmed.lastIndexOf('.')
    val extension = if (dot > 0) trimmed.substring(dot) else ""
    val extensionPoints = extension.codePoints().count().toInt()
    val keepExtension = extensionPoints in 2..6
    val base = if (keepExtension) trimmed.substring(0, dot).codePoints().toArray() else points
    val room = max - 1 - (if (keepExtension) extensionPoints else 0)
    val head = (room + 1) / 2
    val tail = room - head
    return text(base.copyOfRange(0, head)) + "…" + text(base.copyOfRange(base.size - tail, base.size)) +
        (if (keepExtension) extension else "")
}

/** What the button shows after the label: 「（name.jpg）」, or nothing for a share without a name. */
internal fun incomingSharedNameSuffix(fileName: String): String =
    shortenSharedFileName(fileName).takeIf { it.isNotEmpty() }?.let { "（$it）" }.orEmpty()

/** What a screen reader says: the label and the whole name. */
internal fun incomingSharedAttachDescription(fileName: String): String =
    fileName.trim().takeIf { it.isNotEmpty() }?.let { "$INCOMING_SHARED_ATTACH_LABEL: $it" } ?: INCOMING_SHARED_ATTACH_LABEL

@Composable
internal fun IncomingSharedAttachmentButton(
    enabled: Boolean = true,
    /** True when the form took the picture; a picture refused or asked about stays offered (audit 2026-12-08 G17). */
    onAttach: (ImageData) -> Boolean,
) {
    val image by IncomingSharedAttachment.pending.collectAsStateWithLifecycle()
    image?.let { pending ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = enabled,
                // Taken off first, as before (the form then sees no offer), and put back when the form did not take it.
                onClick = { if (IncomingSharedAttachment.consume(pending) && !onAttach(pending)) IncomingSharedAttachment.putBack(pending) },
                // 「破棄」 stays on screen: on a narrow screen the name gives way first.
                modifier = Modifier.weight(1f, fill = false)
                    .semantics { contentDescription = incomingSharedAttachDescription(pending.fileName) }
            ) {
                Text(INCOMING_SHARED_ATTACH_LABEL, maxLines = 1, softWrap = false)
                val suffix = incomingSharedNameSuffix(pending.fileName)
                if (suffix.isNotEmpty()) {
                    Text(suffix, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            TextButton(enabled = enabled, onClick = { IncomingSharedAttachment.consume(pending) }) { Text("破棄", maxLines = 1, softWrap = false) }
        }
    }
}
