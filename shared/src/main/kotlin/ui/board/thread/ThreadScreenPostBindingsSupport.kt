package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.ui.board.relatedThreadPosts
import com.valoser.futacha.shared.ui.board.MediaType
import com.valoser.futacha.shared.ui.board.ThreadReplyDialogStateBinding

internal data class ThreadPostActionHandlers(
    val onSaidane: (Post) -> Unit,
    val onDelRequest: (Post) -> Unit,
    val onOpenDeleteDialog: (Post) -> Unit,
    val onOpenQuoteSelection: (Post) -> Unit,
    val onNgRegister: (Post) -> Unit
)

internal data class ThreadScreenPostActionInputs(
    val currentOverlayState: () -> ThreadPostOverlayState,
    val setOverlayState: (ThreadPostOverlayState) -> Unit,
    val lastUsedDeleteKey: String,
    val currentSaidaneLabel: (Post) -> String?,
    val isSelfPost: (Post) -> Boolean,
    val onShowOptionalMessage: (String?) -> Unit,
    val onSaidaneLabelUpdated: (Post, String) -> Unit,
    val launchUnitAction: ThreadUnitActionLauncher,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val voteSaidane: suspend (Post) -> Any?,
    @com.valoser.futacha.shared.util.OutlivesTheScreen val requestDeletion: suspend (Post) -> Any?
)

/** Runs a send of the thread (そうだね, del) on lasting work, so it ends even when the screen goes. */
internal fun interface ThreadUnitActionLauncher {
    fun launch(
        successMessage: String,
        failurePrefix: String,
        onSuccess: () -> Unit,
        /** Returns the server's own reply when there is one (may 1447424708: show Futaba's words). */
        @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Any?,
    )
}

internal fun buildThreadScreenPostActionHandlers(
    inputs: ThreadScreenPostActionInputs
): ThreadPostActionHandlers {
    return ThreadPostActionHandlers(
        onSaidane = saidane@{ post ->
            val actionState = resolveThreadSaidaneActionState(
                isSelfPost = inputs.isSelfPost(post),
                currentLabel = inputs.currentSaidaneLabel(post)
            )
            inputs.setOverlayState(dismissThreadPostActionOverlay(inputs.currentOverlayState()))
            if (!actionState.shouldProceed) {
                inputs.onShowOptionalMessage(actionState.blockedMessage)
                return@saidane
            }
            var serverReply: Any? = null
            inputs.launchUnitAction.launch(
                actionState.successMessage,
                actionState.failurePrefix,
                {
                    val count = (serverReply as? String)?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                    (count?.let { "そうだねx$it" } ?: actionState.updatedLabel)?.let { updatedLabel ->
                        inputs.onSaidaneLabelUpdated(post, updatedLabel)
                    }
                }
            ) {
                inputs.voteSaidane(post).also { serverReply = it }
            }
        },
        onDelRequest = { post ->
            inputs.setOverlayState(dismissThreadPostActionOverlay(inputs.currentOverlayState()))
            val actionState = resolveThreadDelRequestActionState()
            inputs.launchUnitAction.launch(
                actionState.successMessage,
                actionState.failurePrefix,
                {}
            ) {
                inputs.requestDeletion(post)
            }
        },
        onOpenDeleteDialog = { post ->
            inputs.setOverlayState(
                openThreadDeleteOverlay(
                    currentState = inputs.currentOverlayState(),
                    post = post,
                    lastUsedDeleteKey = inputs.lastUsedDeleteKey
                )
            )
        },
        onOpenQuoteSelection = { post ->
            inputs.setOverlayState(
                openThreadQuoteOverlay(
                    currentState = inputs.currentOverlayState(),
                    post = post
                )
            )
        },
        onNgRegister = { post ->
            val overlayState = resolveThreadNgRegistrationOverlayState(
                currentState = inputs.currentOverlayState(),
                post = post
            )
            inputs.setOverlayState(overlayState.overlayState)
            inputs.onShowOptionalMessage(overlayState.message)
        }
    )
}

internal data class ThreadGalleryCallbacks(
    val onDismiss: () -> Unit,
    val onImageClick: (Post) -> Unit,
    val onImageLongPress: (Post) -> Unit,
    val onPostClick: (Post) -> Unit
)

internal fun buildThreadPostIndexAction(
    currentPosts: List<Post>,
    onScrollToPostIndex: (Int) -> Unit
): (Post) -> Unit {
    return { post ->
        val index = currentPosts.indexOfFirst { it.id == post.id }
        if (index >= 0) {
            onScrollToPostIndex(index)
        }
    }
}

internal fun buildThreadScreenGalleryCallbacks(
    onDismiss: () -> Unit,
    onImageClick: (Post) -> Unit,
    onImageLongPress: (Post) -> Unit,
    onPostClick: (Post) -> Unit
): ThreadGalleryCallbacks {
    return ThreadGalleryCallbacks(
        onDismiss = onDismiss,
        onImageClick = onImageClick,
        onImageLongPress = onImageLongPress,
        onPostClick = onPostClick
    )
}

internal fun buildThreadScreenGalleryCallbacks(
    currentPosts: List<Post>,
    onDismiss: () -> Unit,
    onScrollToPostIndex: (Int) -> Unit
): ThreadGalleryCallbacks {
    val jumpToPost = buildThreadPostIndexAction(
        currentPosts = currentPosts,
        onScrollToPostIndex = onScrollToPostIndex
    )
    return buildThreadScreenGalleryCallbacks(
        onDismiss = onDismiss,
        onImageClick = jumpToPost,
        onImageLongPress = jumpToPost,
        onPostClick = jumpToPost
    )
}

internal data class ThreadPostCardCallbacks(
    val onQuoteClick: (QuoteReference) -> Unit,
    val onQuoteRequested: () -> Unit,
    val onPosterIdClick: (() -> Unit)?,
    val onReferencedByClick: (() -> Unit)?,
    val onSaidaneClick: () -> Unit,
    val onMediaClick: ((String, MediaType) -> Unit)?,
    val onMediaLongPress: ((Post, String, MediaType) -> Unit)?,
    val onLongPress: () -> Unit,
    val onRelatedClick: () -> Unit = {}
)

@androidx.compose.runtime.Composable
internal fun rememberThreadScreenPostCardCallbacks(
    post: Post,
    normalizedPosterId: String?,
    postIndex: Map<String, Post>,
    referencedByMap: Map<String, List<Post>>,
    postsByPosterId: Map<String, List<Post>>,
    quotePreviewState: () -> QuotePreviewState?,
    onShowQuotePreview: (String, List<Post>) -> Unit,
    onQuoteRequestedForPost: (Post) -> Unit,
    onSaidaneClick: (Post) -> Unit,
    onMediaClick: ((String, MediaType) -> Unit)?,
    onMediaLongPress: ((Post, String, MediaType) -> Unit)? = null,
    onPostLongPress: (Post) -> Unit
): ThreadPostCardCallbacks {
    val callbacks = buildThreadScreenPostCardCallbacks(
        post, normalizedPosterId, postIndex, referencedByMap, postsByPosterId, null,
        onShowQuotePreview, onQuoteRequestedForPost, onSaidaneClick, onMediaClick, onMediaLongPress, onPostLongPress
    )
    // Do not read this state during composition: the callback bundle is newly
    // built on every invocation. It is read only when the user acts.
    val current = androidx.compose.runtime.rememberUpdatedState(callbacks)
    val currentQuotePreview = androidx.compose.runtime.rememberUpdatedState(quotePreviewState)
    return androidx.compose.runtime.remember(post.id, callbacks.onPosterIdClick != null,
        callbacks.onReferencedByClick != null, callbacks.onMediaClick != null, callbacks.onMediaLongPress != null) {
        ThreadPostCardCallbacks(
            onQuoteClick = { current.value.onQuoteClick(it) },
            onQuoteRequested = { current.value.onQuoteRequested() },
            onPosterIdClick = callbacks.onPosterIdClick?.let { { current.value.onPosterIdClick?.invoke() } },
            onReferencedByClick = callbacks.onReferencedByClick?.let { { current.value.onReferencedByClick?.invoke() } },
            onSaidaneClick = { current.value.onSaidaneClick() },
            onMediaClick = callbacks.onMediaClick?.let { { url, type -> current.value.onMediaClick?.invoke(url, type) } },
            onMediaLongPress = callbacks.onMediaLongPress?.let { { value, url, type -> current.value.onMediaLongPress?.invoke(value, url, type) } },
            onLongPress = { if (canHandleThreadPostLongPress(currentQuotePreview.value())) current.value.onLongPress() },
            onRelatedClick = { current.value.onRelatedClick() }
        )
    }
}

internal fun buildThreadScreenPostCardCallbacks(
    post: Post,
    normalizedPosterId: String?,
    postIndex: Map<String, Post>,
    referencedByMap: Map<String, List<Post>>,
    postsByPosterId: Map<String, List<Post>>,
    quotePreviewState: QuotePreviewState?,
    onShowQuotePreview: (String, List<Post>) -> Unit,
    onQuoteRequestedForPost: (Post) -> Unit,
    onSaidaneClick: (Post) -> Unit,
    onMediaClick: ((String, MediaType) -> Unit)?,
    onMediaLongPress: ((Post, String, MediaType) -> Unit)? = null,
    onPostLongPress: (Post) -> Unit
): ThreadPostCardCallbacks {
    return ThreadPostCardCallbacks(
        onRelatedClick = { onShowQuotePreview("関連レス No.${post.id}", relatedThreadPosts(post, postIndex.values)) },
        onQuoteClick = { reference ->
            val targets = resolveQuotePreviewTargets(reference.targetPostIds, postIndex)
            onShowQuotePreview(reference.text, targets)
        },
        onQuoteRequested = {
            onQuoteRequestedForPost(post)
        },
        onPosterIdClick = normalizedPosterId
            ?.let { normalizedId ->
                postsByPosterId[normalizedId]
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { sameIdPosts ->
                        {
                            onShowQuotePreview("ID:$normalizedId のレス", sameIdPosts)
                        }
                    }
            },
        onReferencedByClick = referencedByMap[post.id]
            ?.takeIf { it.isNotEmpty() }
            ?.let { referencingPosts ->
                {
                    onShowQuotePreview(">>${post.id} を引用したレス", referencingPosts)
                }
        },
        onSaidaneClick = { onSaidaneClick(post) },
        onMediaClick = onMediaClick,
        onMediaLongPress = onMediaLongPress,
        onLongPress = {
            if (canHandleThreadPostLongPress(quotePreviewState)) {
                onPostLongPress(post)
            }
        }
    )
}

internal data class ThreadQuotePreviewCallbacks(
    val onDismiss: () -> Unit,
    val onQuoteClick: (QuoteReference) -> Unit
)

internal fun buildThreadScreenQuotePreviewPresenter(
    isScrolling: () -> Boolean,
    posterIdLabels: Map<String, PosterIdLabel>,
    setState: (QuotePreviewState?) -> Unit
): (String, List<Post>) -> Unit {
    return { quoteText, targets ->
        setState(
            resolveQuotePreviewState(
                isScrolling = isScrolling(),
                quoteText = quoteText,
                targetPosts = targets,
                posterIdLabels = posterIdLabels
            )
        )
    }
}

internal fun buildThreadScreenQuotePreviewCallbacks(
    postIndex: Map<String, Post>,
    onDismiss: () -> Unit,
    onShowQuotePreview: (String, List<Post>) -> Unit
): ThreadQuotePreviewCallbacks {
    return ThreadQuotePreviewCallbacks(
        onDismiss = onDismiss,
        onQuoteClick = { reference ->
            val targets = resolveQuotePreviewTargets(reference.targetPostIds, postIndex)
            onShowQuotePreview(reference.text, targets)
        }
    )
}

internal fun buildThreadScreenQuoteSelectionConfirmHandler(
    replyDialogBinding: ThreadReplyDialogStateBinding,
    currentOverlayState: () -> ThreadPostOverlayState,
    setOverlayState: (ThreadPostOverlayState) -> Unit
): (List<String>) -> Unit {
    return { selectedLines ->
        val updatedState = appendQuoteSelectionToReplyDialog(
            state = replyDialogBinding.currentState(),
            selectedLines = selectedLines
        )
        if (updatedState != null) {
            replyDialogBinding.setState(updatedState)
        }
        setOverlayState(dismissThreadQuoteOverlay(currentOverlayState()))
    }
}

internal data class ThreadMediaPreviewDialogCallbacks(
    val onDismiss: () -> Unit,
    val onNavigateNext: () -> Unit,
    val onNavigatePrevious: () -> Unit,
    val onSave: (MediaPreviewEntry) -> Unit
)

internal fun buildThreadScreenMediaPreviewDialogCallbacks(
    mediaPreviewState: () -> ThreadMediaPreviewState,
    setMediaPreviewState: (ThreadMediaPreviewState) -> Unit,
    totalCount: Int,
    onSave: (MediaPreviewEntry) -> Unit
): ThreadMediaPreviewDialogCallbacks {
    return ThreadMediaPreviewDialogCallbacks(
        onDismiss = {
            setMediaPreviewState(
                dismissThreadMediaPreview(mediaPreviewState())
            )
        },
        onNavigateNext = {
            setMediaPreviewState(
                moveToNextThreadMediaPreview(
                    currentState = mediaPreviewState(),
                    totalCount = totalCount
                )
            )
        },
        onNavigatePrevious = {
            setMediaPreviewState(
                moveToPreviousThreadMediaPreview(
                    currentState = mediaPreviewState(),
                    totalCount = totalCount
                )
            )
        },
        onSave = onSave
    )
}

/**
 * The notice after そうだね / del: our words, then Futaba's own reply as it came (may 1447424708: the app's message was not
 * what Futaba said). Tags are taken out and a long reply is cut; an empty reply (a repository that does not report it) adds nothing.
 */
internal fun futachaRemoteResultMessage(successMessage: String, reply: String?): String {
    val text = reply.orEmpty().replace(Regex("<[^>]*>"), " ").replace(Regex("[${REGEX_SPACE}]+"), " ").trim()
    if (text.isEmpty()) return successMessage
    val shown = if (text.length > FUTACHA_REMOTE_REPLY_MAX_CHARS) text.cutText(FUTACHA_REMOTE_REPLY_MAX_CHARS) + "…" else text
    return "$successMessage（ふたばの返事：$shown）"
}

internal const val FUTACHA_REMOTE_REPLY_MAX_CHARS = 80
