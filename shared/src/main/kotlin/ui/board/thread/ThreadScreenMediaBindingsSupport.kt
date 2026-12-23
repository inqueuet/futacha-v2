package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.MediaType
internal data class ThreadScreenMediaBindings(
    val normalizePreviewState: () -> Unit,
    val onMediaClick: (String, MediaType) -> Unit
)

internal fun buildThreadScreenMediaBindings(
    coroutineScope: CoroutineScope,
    currentPreviewState: () -> ThreadMediaPreviewState,
    setPreviewState: (ThreadMediaPreviewState) -> Unit,
    currentEntries: () -> List<MediaPreviewEntry>,
    ensureMediaPreviewCollection: suspend () -> MediaPreviewCollection,
    tell: (String) -> Unit,
): ThreadScreenMediaBindings {
    return ThreadScreenMediaBindings(
        normalizePreviewState = {
            resolveThreadMediaPreviewNormalizationState(
                currentState = currentPreviewState(),
                totalCount = currentEntries().size
            )?.let(setPreviewState)
        },
        onMediaClick = { url, mediaType ->
            coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val collection = ensureMediaPreviewCollection()
                    val nextPreviewState = resolveThreadMediaClickState(
                        currentState = currentPreviewState(),
                        entries = collection.entries,
                        indexByKey = collection.indexByKey,
                        url = url,
                        mediaType = mediaType
                    )
                    if (nextPreviewState != null) {
                        setPreviewState(nextPreviewState)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    Logger.e(
                        "ThreadMediaPreview",
                        "Failed to open media preview for $url",
                        error
                    )
                    tell("画像・動画を開けませんでした")
                }
            }
        }
    )
}
