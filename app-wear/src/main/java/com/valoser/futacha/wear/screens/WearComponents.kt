package com.valoser.futacha.wear.screens

import com.valoser.futacha.wear.NOTIFICATION_ASK_BUTTON
import com.valoser.futacha.wear.NOTIFICATION_SETTINGS_BUTTON
import com.valoser.futacha.wear.NotificationAskState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchPostPreview
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshotFreshness
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.classifyWatchSnapshotFreshness
import com.valoser.futacha.shared.watch.isWatchReadAloudStatusFreshOnWatch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics

internal val ReadAloudColor = Color(0xFF8ED6A5)
internal val WatchWordColor = Color(0xFFFFD56A)

/**
 * One watch screen: [ScreenScaffold] around a [TransformingLazyColumn] that the crown or bezel
 * scrolls (the rotary behaviour is set explicitly; Phase 9, 9-2). [edgeButton] sits at the bottom edge.
 */
@Composable
internal fun WearListScreen(
    edgeButton: (@Composable BoxScope.() -> Unit)? = null,
    content: TransformingLazyColumnScope.() -> Unit
) {
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    // Round screens: keep items inside the circle with the Wear guideline's 5.2% side margin,
    // and let items shrink and morph at the top and bottom edges as they scroll.
    val sideMargin = (LocalConfiguration.current.screenWidthDp * WEAR_LIST_SIDE_MARGIN_FRACTION).dp
    val list: @Composable BoxScope.(PaddingValues) -> Unit = { padding ->
        CompositionLocalProvider(LocalWearTransformationSpec provides spec) {
            TransformingLazyColumn(
                state = state,
                contentPadding = PaddingValues(
                    start = padding.calculateStartPadding(LayoutDirection.Ltr) + sideMargin,
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(LayoutDirection.Ltr) + sideMargin,
                    bottom = padding.calculateBottomPadding()
                ),
                rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(state),
                modifier = Modifier.fillMaxSize(),
                content = content
            )
        }
    }
    if (edgeButton != null) {
        ScreenScaffold(scrollState = state, edgeButton = edgeButton, content = list)
    } else {
        ScreenScaffold(scrollState = state, content = list)
    }
}

internal const val WEAR_LIST_SIDE_MARGIN_FRACTION = 0.052f

internal val LocalWearTransformationSpec = staticCompositionLocalOf<TransformationSpec?> { null }

@Composable
internal fun TransformingLazyColumnItemScope.surfaceModifier(): Pair<Modifier, SurfaceTransformation?> {
    val spec = LocalWearTransformationSpec.current ?: return Modifier.fillMaxWidth() to null
    return Modifier.fillMaxWidth().transformedHeight(this, spec) to SurfaceTransformation(spec)
}

/**
 * For list items that are not surfaces (text, a row of buttons): the same height and
 * shrink/fade at the round screen's top and bottom edges as the buttons and cards get.
 */
@Suppress("ModifierFactoryExtensionFunction") // Reads the item scope and a CompositionLocal, so it cannot be a plain Modifier extension.
@Composable
internal fun TransformingLazyColumnItemScope.transformingItemModifier(): Modifier {
    val spec = LocalWearTransformationSpec.current ?: return Modifier.fillMaxWidth()
    val itemScope = this
    return Modifier
        .fillMaxWidth()
        .transformedHeight(itemScope, spec)
        .graphicsLayer { with(itemScope) { with(spec) { applyContainerTransformation(scrollProgress) } } }
}

@Composable
internal fun TransformingLazyColumnItemScope.ScreenTitle(title: String) {
    ListHeader(modifier = transformingItemModifier()) {
        Text(text = title, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun TransformingLazyColumnItemScope.SectionTitle(text: String) {
    ListHeader(modifier = transformingItemModifier()) {
        Text(text = text, style = MaterialTheme.typography.titleSmall)
    }
}

/** A centred text list item that shrinks and fades at the round screen's edges instead of being cut. */
@Composable
internal fun TransformingLazyColumnItemScope.CenterText(
    text: String,
    color: Color = Color.Unspecified,
    maxLines: Int = 2
) {
    PlainCenterText(text = text, color = color, maxLines = maxLines, modifier = transformingItemModifier())
}

@Composable
private fun PlainCenterText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    maxLines: Int = 2
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = modifier
    )
}

@Composable
internal fun TransformingLazyColumnItemScope.MutedText(text: String) {
    CenterText(text = text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The connection label, then each status notice as its own list item with no line limit, so a
 * long notice (the notification-settings instruction) is never cut and shrinks at the edges by itself.
 */
internal fun TransformingLazyColumnScope.watchStatusItems(
    isPhoneReachable: Boolean?,
    statusMessage: String?
) {
    item { CenterText(text = buildPhoneConnectionLabel(isPhoneReachable), maxLines = 1) }
    statusNoticeItems(statusMessage)
}

/** Each line of [statusMessage] (notices are joined with newlines) as its own unlimited list item. */
internal fun TransformingLazyColumnScope.statusNoticeItems(statusMessage: String?) {
    splitStatusNotices(statusMessage).forEach { notice ->
        item { StatusNoticeText(notice) }
    }
}

/** The reason for the notification permission and the ways still open to allow it (none once allowed). */
internal fun TransformingLazyColumnScope.notificationAskItems(state: NotificationAskState?) {
    val ui = state?.ui ?: return
    item { StatusNoticeText(ui.reason) }
    if (ui.canAsk) item { ActionButton(label = NOTIFICATION_ASK_BUTTON, onClick = state.ask) }
    if (ui.canOpenSettings) item { ActionButton(label = NOTIFICATION_SETTINGS_BUTTON, onClick = state.openSettings) }
    if (ui.canOpenSettings && state.settingsNotOpened) item { StatusNoticeText(com.valoser.futacha.wear.NOTIFICATION_SETTINGS_NOT_OPENED) }
}

internal fun splitStatusNotices(statusMessage: String?): List<String> =
    statusMessage?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

@Composable
private fun TransformingLazyColumnItemScope.StatusNoticeText(notice: String) {
    CenterText(text = notice, color = MaterialTheme.colorScheme.tertiary, maxLines = Int.MAX_VALUE)
}

@Composable
internal fun TransformingLazyColumnItemScope.ActionButton(label: String, onClick: () -> Unit) =
    ActionButton(label = label, spokenLabel = null, onClick = onClick)

/**
 * A button whose screen reader name is [spokenLabel] when given (the short [label] shown cannot tell two similar items
 * apart: the same title's start, or none).
 */
@Composable
internal fun TransformingLazyColumnItemScope.ActionButton(label: String, spokenLabel: String?, onClick: () -> Unit) {
    val (modifier, transformation) = surfaceModifier()
    val named = if (spokenLabel == null) modifier else modifier.semantics { contentDescription = spokenLabel }
    Button(onClick = onClick, modifier = named, transformation = transformation) {
        Text(
            text = label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = if (spokenLabel == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().clearAndSetSemantics {}
        )
    }
}

@Composable
internal fun TransformingLazyColumnItemScope.BoardRow(
    board: WatchBoard,
    threadCount: Int,
    unreadCount: Int,
    onClick: () -> Unit
) {
    val (modifier, transformation) = surfaceModifier()
    Button(
        onClick = onClick,
        modifier = modifier,
        transformation = transformation,
        secondaryLabel = {
            Text(
                text = if (unreadCount > 0) "${threadCount}スレ / +$unreadCount" else "${threadCount}スレ",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) {
        Text(
            text = board.name,
            fontWeight = if (board.pinned) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun TransformingLazyColumnItemScope.ThreadRow(
    thread: WatchThreadSummary,
    nowMillis: Long,
    onClick: () -> Unit
) {
    val (modifier, transformation) = surfaceModifier()
    TitleCard(
        onClick = onClick,
        modifier = modifier,
        transformation = transformation,
        title = {
            Text(
                text = thread.title,
                fontWeight = if (thread.isWatchWordMatch) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) {
        Text(
            text = "${thread.boardName} / ${thread.replyCount}レス / +${thread.newReplyCount}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (thread.isWatchWordMatch) {
            Text(
                text = "監視ワード",
                style = MaterialTheme.typography.bodySmall,
                color = WatchWordColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        thread.freshReadAloudStatus(nowMillis)?.let { status ->
            Text(
                text = status.label(),
                style = MaterialTheme.typography.bodySmall,
                color = ReadAloudColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A saved post: plain text, not a card, since there is nothing to open. */
@Composable
internal fun TransformingLazyColumnItemScope.PreviewPostRow(post: WatchPostPreview) {
    // Centred, with extra side padding on top of the list margin so the lines stay inside the circle.
    Text(
        text = "No.${post.postId}\n${post.text}",
        style = MaterialTheme.typography.bodySmall,
        maxLines = 6,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = transformingItemModifier()
            .padding(horizontal = PREVIEW_POST_SIDE_PADDING, vertical = 4.dp)
    )
}

internal val PREVIEW_POST_SIDE_PADDING = 12.dp

internal fun WatchReadAloudStatus.label(): String = buildReadAloudStatusLabel(
    stateName = state.name,
    postId = postId,
    currentIndex = currentIndex,
    totalPosts = totalPosts
)

internal fun buildReadAloudStatusLabel(
    stateName: String,
    postId: String?,
    currentIndex: Int,
    totalPosts: Int
): String {
    val stateLabel = when (stateName) {
        "Speaking" -> "読み上げ中"
        "Paused" -> "一時停止中"
        else -> "読み上げ"
    }
    val postLabel = postId?.let { "No.$it" } ?: "${currentIndex + 1}/$totalPosts"
    return "$stateLabel $postLabel"
}

private fun formatSnapshotGeneratedAt(epochMillis: Long): String {
    if (epochMillis <= 0L) return "--:--"
    return SimpleDateFormat("HH:mm", Locale.JAPAN).format(Date(epochMillis))
}

internal fun buildSnapshotSyncLabel(generatedAtMillis: Long, nowMillis: Long): String {
    val timeLabel = formatSnapshotGeneratedAt(generatedAtMillis)
    return when (classifyWatchSnapshotFreshness(generatedAtMillis, nowMillis)) {
        WatchSnapshotFreshness.Fresh -> "同期 $timeLabel"
        WatchSnapshotFreshness.Stale -> "同期古い $timeLabel"
        // The snapshot is dated ahead of the watch clock: say so instead of "old".
        WatchSnapshotFreshness.ClockSkew -> "時計ずれ $timeLabel"
    }
}

internal fun buildPhoneConnectionLabel(isPhoneReachable: Boolean?): String = when (isPhoneReachable) {
    true -> "スマホ接続中"
    false -> "キャッシュ表示"
    null -> "接続確認中"
}

internal fun WatchThreadSummary.freshReadAloudStatus(nowMillis: Long): WatchReadAloudStatus? {
    val status = readAloudStatus ?: return null
    return status.takeIf { isWatchReadAloudStatusFreshOnWatch(it.updatedAtMillis, nowMillis) }
}

/** A board or thread the snapshot no longer holds; swipe back to leave. */
@Composable
internal fun MissingItemView() {
    WearListScreen {
        item { MutedText("見つかりません（同期で消えました）") }
    }
}
