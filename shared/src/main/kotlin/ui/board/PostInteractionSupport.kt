package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import androidx.compose.foundation.indication
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter
import kotlinx.coroutines.yield

internal const val POST_TAP_BEHAVIOR_KEY = "controlPostTapBehavior"
internal val LocalRelatedPostTap = compositionLocalOf { false }

@Composable
internal fun PostActionPreview(postNo: String, messageHtml: String, modifier: Modifier = Modifier) {
    val text = remember(messageHtml) { postBodyHtmlFor(messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText().trim().ifEmpty { "本文なし" } }
    Column(modifier.fillMaxWidth().privacyWindowFilter().testTag("post-action-preview").padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("No.$postNo", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        Text(text, modifier = Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState()),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Includes the selected post, direct sources and direct replies once, in original display order. */
internal fun relatedThreadPosts(post: Post, posts: Collection<Post>): List<Post> {
    val parents = post.quoteReferences.flatMap { it.replyTargetPostIds }.toSet()
    return posts.filter { candidate ->
        candidate.id == post.id || candidate.id in parents ||
            candidate.quoteReferences.any { post.id in it.replyTargetPostIds }
    }.distinctBy { it.id }
}

internal suspend fun relatedCompatPosts(postNo: String, posts: List<ClassicPostSnapshot>): List<ClassicPostSnapshot> {
    val selected = posts.firstOrNull { it.postNo == postNo } ?: return emptyList()
    fun targets(post: ClassicPostSnapshot): Set<String> {
        if (post.isContentRedacted) return emptySet()
        if (post.quoteReferences.isNotEmpty()) return post.quoteReferences.flatMap { it.replyTargetPostIds }.toSet()
        return postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText().lineSequence().mapNotNull(::classicQuoteQueryForLine)
            .flatMap { resolveCompatQuotePosts(posts, post.position, it).asSequence().map { match -> match.postNo } }.toSet()
    }
    val parents = targets(selected)
    return posts.filterIndexed { index, post ->
        if (index % 64 == 0) yield()
        post.postNo == postNo || post.postNo in parents || postNo in targets(post)
    }.distinctBy { it.postNo }
}

/**
 * Does not consume taps, links, media gestures or scrolling. Owner 2026-12-09 (standard components): the press is an
 * interaction source's PressInteraction, drawn by Material's ripple in [color], as a clickable's would be; the touch is
 * only watched, because the post's own tap and long press (and its links) keep it.
 */
internal fun Modifier.postPressFeedback(identity: String, color: Color): Modifier = composed {
    val interactionSource = remember(identity) { androidx.compose.foundation.interaction.MutableInteractionSource() }
    this.indication(interactionSource, androidx.compose.material3.ripple(color = color)).pointerInput(identity) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false,
                pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            val press = androidx.compose.foundation.interaction.PressInteraction.Press(down.position)
            interactionSource.tryEmit(press)
            var released = false
            try {
                do {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (event.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) break
                    released = event.changes.none { it.pressed }
                } while (!released)
            } finally {
                interactionSource.tryEmit(
                    if (released) androidx.compose.foundation.interaction.PressInteraction.Release(press)
                    else androidx.compose.foundation.interaction.PressInteraction.Cancel(press)
                )
            }
        }
    }
}
