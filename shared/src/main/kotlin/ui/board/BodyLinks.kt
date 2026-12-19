package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import com.valoser.futacha.shared.util.TakenRanges
import kotlinx.coroutines.withTimeoutOrNull

/*
 * The links of a post's body, for every mode: one part makes them, finds the one under a touch, and runs them.
 *
 * - **Every link is its own link** (a LinkAnnotation): TalkBack lists each one, a keyboard reaches each one, and a press
 *   runs that one. Before, three modes had one action for the whole body that opened the first quote or URL, and only a
 *   finger could reach the others.
 * - **One rule for the character under a touch** ([bodyCharacterAt]): the blank space beside a short line, below the
 *   text, or past the end of a line is no character, so it opens nothing. Three modes took the nearest character, so a
 *   touch in the blank space beside a line opened the link at its end.
 * - **The latest callbacks run**: a link made for a body calls what the screen passes now, not what it passed when the
 *   body was first laid out (a body that stayed the same while its post's pictures changed opened the earlier list).
 * - **Overlaps are found in O(log n)** ([TakenRanges]): a list that scanned every earlier link cost n² for n links.
 */

/** A link of a body: its characters `[start, end)` and the string annotation it was made from ([tag], [item]). */
@Immutable
data class BodyLink(val start: Int, val end: Int, val tag: String, val item: String)

/** A body link's own look: nothing over the body's spans, so making a link never changes how the body looks. */
internal val BODY_LINK_LOOK = androidx.compose.ui.text.TextLinkStyles(style = androidx.compose.ui.text.SpanStyle())

/** A body's text with its links, and the link at a character. */
@Immutable
class BodyLinks internal constructor(val text: AnnotatedString, private val taken: TakenRanges<BodyLink>) {
    /** The link that covers the character at [offset], or null. */
    fun at(offset: Int): BodyLink? = taken.at(offset)
}

/**
 * [shown] with its string annotations made into links: hidden text first (its own mark, [AIMOGE_SPOILER_TAG], so a press
 * on it reveals it), then [tags] in their order. A range that overlaps one taken earlier stays plain text, as does one
 * [keep] refuses. A press (a finger, a keyboard, TalkBack) calls the latest [onLink]. [keep] is part of the key: pass a
 * remembered one.
 */
@Composable
fun rememberBodyLinks(
    shown: AnnotatedString,
    tags: List<String>,
    keep: (BodyLink) -> Boolean,
    onLink: (BodyLink) -> Unit,
): BodyLinks {
    val latest = rememberUpdatedState(onLink)
    return remember(shown, tags, keep) { bodyLinksOf(shown, tags, keep) { latest.value(it) } }
}

/** What [rememberBodyLinks] makes; [onLink] is called as it is (the composable passes the latest through it). */
internal fun bodyLinksOf(
    shown: AnnotatedString,
    tags: List<String>,
    keep: (BodyLink) -> Boolean,
    onLink: (BodyLink) -> Unit,
): BodyLinks {
    require(AIMOGE_SPOILER_TAG !in tags) { "hidden text is always linked first" }
    val taken = TakenRanges<BodyLink>()
    (listOf(AIMOGE_SPOILER_TAG) + tags).forEach { tag ->
        shown.getStringAnnotations(tag, 0, shown.length).forEach { annotation ->
            val link = BodyLink(annotation.start, annotation.end, annotation.tag, annotation.item)
            if (tag == AIMOGE_SPOILER_TAG || keep(link)) taken.tryTake(link.start, link.end, link)
        }
    }
    if (taken.isEmpty()) return BodyLinks(shown, taken)
    val text = AnnotatedString.Builder(shown).apply {
        // Each link says its look itself: the body's own spans. A link with no styles is drawn by Material's Text with its
        // default link look (an underline and the theme's colour), which changed the frozen modes' bodies.
        taken.forEach { link ->
            addLink(LinkAnnotation.Clickable("${link.tag}:${link.item}", BODY_LINK_LOOK) { onLink(link) }, link.start, link.end)
        }
    }.toAnnotatedString()
    return BodyLinks(text, taken)
}

/**
 * Shows [content] (a body's text with its links) with every link taking exactly its own characters. Compose widens a
 * small touch target to 48dp, so a tap on plain words up to a line away from a link opened the link (on a device: a tap
 * on the first word opened the quote on the next line), against the rule that a link opens only on its own characters.
 * Every body puts its text inside this (a structural test).
 */
@Composable
fun BodyLinkTouches(content: @Composable () -> Unit) {
    val current = androidx.compose.ui.platform.LocalViewConfiguration.current
    val exact = remember(current) {
        object : androidx.compose.ui.platform.ViewConfiguration by current {
            override val minimumTouchTargetSize: androidx.compose.ui.unit.DpSize get() = androidx.compose.ui.unit.DpSize.Zero
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalViewConfiguration provides exact, content = content)
}

/**
 * The character under [position], or null when the touch is beside, above or below the text of its line, or on no
 * character's own box (the nearest character of a touch in the blank space beside a short line is not under it).
 */
fun TextLayoutResult.bodyCharacterAt(position: Offset): Int? {
    if (position.y < 0f || position.y > size.height) return null
    val line = getLineForVerticalPosition(position.y)
    if (position.x < getLineLeft(line) || position.x > getLineRight(line)) return null
    val offset = getOffsetForPosition(position)
    // The offset is the caret nearest the touch: the character before it when the touch is on its right half.
    return listOf(offset, offset - 1).firstOrNull { candidate ->
        candidate >= getLineStart(line) && candidate < getLineEnd(line) && candidate < layoutInput.text.length &&
            getBoundingBox(candidate).contains(position)
    }
}

/**
 * A long press of a body with [links], watched before the links (they take the touch-down, and a LinkAnnotation has no
 * long press). [onLongPress] gets the link under the press (null off the links) and answers what to do. Off the links,
 * null leaves the press to whatever encloses the text (a card's own long click); on a link, a long press is always the
 * body's, and its release is taken (neither the link nor a tap takes it). The latest [onLongPress] is asked. [felt]: the
 * mode's long presses give a haptic (ふたちゃ's do; the other modes' never did, and keep it so).
 */
@Composable
fun rememberBodyLongPress(
    links: BodyLinks,
    layout: () -> TextLayoutResult?,
    felt: Boolean,
    onLongPress: (BodyLink?) -> (() -> Unit)?,
): Modifier {
    val latest = rememberUpdatedState(onLongPress)
    val latestLayout = rememberUpdatedState(layout)
    val haptic = LocalHapticFeedback.current
    return Modifier.pointerInput(links, haptic) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || change.isConsumed ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) {
                        break
                    }
                }
            }
            if (endedEarly != null) return@awaitEachGesture
            val link = latestLayout.value()?.bodyCharacterAt(down.position)?.let(links::at)
            val action = latest.value(link)
            if (action == null && link == null) return@awaitEachGesture
            if (action != null) {
                // A long press is felt, as a clickable's long click is (where the mode's long presses are felt at all).
                if (felt) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                action()
            }
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) break
            }
        }
    }
}
