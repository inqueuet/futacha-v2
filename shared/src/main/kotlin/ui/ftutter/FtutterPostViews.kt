package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.ui.lazy.uniqueItems
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.Post
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import com.valoser.futacha.shared.ui.board.aimogeSpoilerAt
import com.valoser.futacha.shared.ui.board.toggleAimogeSpoiler
import com.valoser.futacha.shared.ui.board.withAimogeDecorations
import com.valoser.futacha.shared.ui.board.aimogeHiddenTextSemantics
import com.valoser.futacha.shared.ui.board.AIMOGE_SPOILER_TAG
import com.valoser.futacha.shared.ui.board.BodyLink
import com.valoser.futacha.shared.ui.board.BodyLinkTouches
import com.valoser.futacha.shared.ui.board.rememberBodyLinks
import com.valoser.futacha.shared.ui.board.rememberBodyLongPress
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// How a post of the ftutter thread is drawn: header, body, images and the quote popup stack. Split out of FtutterThread.kt.

/** レス1件（原作 Resu）。区切り線→見出し→本文と画像→区切り線。 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun FtutterPostView(
    index: Int,
    depth: Int,
    context: FtutterThreadContext,
    actions: FtutterPostActions,
    highlighted: Boolean,
    inPopup: Boolean
) {
    val colors = LocalFtutterColors.current
    // 行の組み立てはメインスレッドの外で行うので、レスが入れ替わった直後の1回は前の行が残り得る。
    val post = context.posts.getOrNull(index) ?: return
    val settings = context.settings
    val design = context.design
    val mark = ftutterPostMark(post, context.selfIds, depth)
    val lineColor = when (mark) {
        FtutterPostMark.SELF -> colors.kakikomi
        FtutterPostMark.REPLY_TO_SELF -> colors.henshin
        FtutterPostMark.CHILD -> colors.outline
        FtutterPostMark.NONE -> Color.Transparent
    }
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun rowTop(): Float = coords[0]?.takeIf { it.isAttached }?.boundsInRoot()?.top ?: 0f
    Column(
        Modifier.fillMaxWidth()
            .padding(start = ftutterIndentDp(depth).dp)
            .onGloballyPositioned { coords[0] = it }
            .background(ftutterPostBackground(highlighted, mark, context.replyToSelfTint, colors.highlight, colors.henshin))
            .drawBehind {
                if (lineColor != Color.Transparent) drawRect(lineColor, size = androidx.compose.ui.geometry.Size(2.dp.toPx(), size.height))
            }
            .combinedClickable(
                onClick = { actions.onPostTap(index, rowTop()) },
                onLongClick = { actions.onPostLongPress(index) }
            )
            .testTag(if (inPopup) "ftutter-popup-post" else "ftutter-post")
    ) {
        HorizontalDivider(color = colors.outline)
        Column(
            Modifier.padding(
                start = settings.paddingLeft.dp, end = settings.paddingRight.dp,
                top = settings.paddingTop.dp, bottom = settings.paddingBottom.dp
            )
        ) {
            val hasAnyImage = !post.thumbnailUrl.isNullOrBlank()
            // H7：原作は1レス目の画像を見出しの上に全幅で出す（最大の高さは「スレ画の最大高さ」）。
            val opOnTop = hasAnyImage && index == 0 && !inPopup
            if (opOnTop) {
                FtutterOpImage(post, settings, design, actions)
                Spacer(Modifier.height(settings.paddingTextFile.dp))
            }
            FtutterPostHeader(index, post, context, actions) { rowTop() }
            if (remember(post.messageHtml) { com.valoser.futacha.shared.model.isAdministratorWriting(post.messageHtml) })
                com.valoser.futacha.shared.ui.AdministratorWritingLabel(Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(settings.paddingHeaderText.dp))
            val hasImage = hasAnyImage && !opOnTop
            val image: @Composable () -> Unit = { FtutterPostImage(index, post, settings, design, actions) }
            if (hasImage && settings.imagePosition == FtutterImagePosition.TOP) {
                image(); Spacer(Modifier.height(settings.paddingTextFile.dp))
            }
            Row {
                if (hasImage && settings.imagePosition == FtutterImagePosition.LEFT) {
                    image(); Spacer(Modifier.width(settings.paddingTextFile.dp))
                }
                Box(Modifier.weight(1f, fill = false)) {
                    FtutterPostBody(index, post, context, actions, shorten = settings.quoteShorten && depth > 0 && !inPopup) { rowTop() }
                }
                if (hasImage && settings.imagePosition == FtutterImagePosition.RIGHT) {
                    Spacer(Modifier.width(settings.paddingTextFile.dp)); image()
                }
            }
            if (hasImage && settings.imagePosition == FtutterImagePosition.BOTTOM) {
                Spacer(Modifier.height(settings.paddingTextFile.dp)); image()
            }
            // あいもげ: the post's 2nd and 3rd files, each opening its own page of the viewer.
            val extraAttachments = remember(post) { com.valoser.futacha.shared.service.threadSaveExtraAttachments(post) }
            if (extraAttachments.isNotEmpty()) {
                val alpha = if (settings.isPrivacy) (1.0 - design.privacyThread).toFloat() else 1f
                com.valoser.futacha.shared.ui.image.PostExtraAttachments(
                    attachments = extraAttachments,
                    postKey = post.id,
                    size = 96.dp,
                    onClick = { url, _ -> actions.onInlineImageTap(index, url) },
                    imageModifier = androidx.compose.ui.Modifier.graphicsLayer { this.alpha = alpha },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(top = settings.paddingTextFile.dp)
                )
            }
            FtutterApuPreviews(post.messageHtml, settings,
                if (settings.isPrivacy) (1.0 - design.privacyThread).toFloat() else 1f, actions.apuLoaded) { url -> actions.onInlineImageTap(index, url) }
        }
        HorizontalDivider(color = colors.outline)
    }
}

/** 見出し（原作 ResuHeader）：番号と返信数｜題名｜名前｜メール｜日時｜ID (n/m)｜No.｜そうだね｜ファイル名。 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun FtutterPostHeader(
    index: Int,
    post: Post,
    context: FtutterThreadContext,
    actions: FtutterPostActions,
    rowTop: () -> Float
) {
    val colors = LocalFtutterColors.current
    val size = context.design.resuHeaderFontSize.sp
    val base = colors.headerText
    val openUrl = rememberFtutterUrlLauncher()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        val replyCount = context.replies[post.id]?.size ?: 0
        val replyColor = ftutterReplyCountColor(replyCount) ?: base
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (replyCount > 0) Modifier.clickable { actions.onRepliesTap(index, rowTop()) }.testTag("ftutter-reply-count") else Modifier
        ) {
            Text("${post.displayNumber ?: index}", color = replyColor, fontSize = size)
            if (replyCount > 0) {
                Spacer(Modifier.width(1.dp))
                Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null, tint = replyColor,
                    modifier = Modifier.size(with(LocalDensity.current) { size.toDp() }))
                Text("$replyCount", color = replyColor, fontSize = size)
            }
        }
        post.subject?.takeIf { it.isNotBlank() }?.let { Text(it, color = base, fontSize = size) }
        post.author?.takeIf { it.isNotBlank() }?.let { Text(it, color = base, fontSize = size) }
        post.mail?.takeIf { it.isNotBlank() }?.let { mail ->
            Text(
                mail, color = colors.link, fontSize = size, textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable { ftutterMailTarget(mail)?.let(openUrl) }
            )
        }
        Text(ftutterTimestampWithoutIdentity(post), color = base, fontSize = size)
        context.idCounts[post.id]?.let { id ->
            val label = if (id.total > 1) "${id.display} (${id.nth}/${id.total})" else id.display
            Text(
                label, color = ftutterIdCountColor(id.total) ?: base, fontSize = size,
                modifier = Modifier.combinedClickable(
                    onClick = { actions.onIdTap(index, rowTop()) },
                    onLongClick = { actions.onIdLongPress(index) }
                ).testTag("ftutter-post-id")
            )
        }
        Text("No.${post.id}", color = base, fontSize = size)
        val soudane = maxOf(ftutterSoudaneCount(post.saidaneLabel), context.soudaneSent[post.id] ?: 0)
        if (soudane > 0) Text("そうだねx$soudane", color = ftutterSoudaneColor(soudane, colors.text), fontSize = size)
        ftutterHeaderFileName(post)?.let {
            Text(it, color = Color(0xFF448AFF), fontSize = size)
        }
    }
}

/** 本文（原作 ResuText）：通常・赤（削除）・リンク・引用 #789922、検索語は背景で強調。引用とリンクだけタップできる。 */
@Composable
private fun FtutterPostBody(
    index: Int,
    post: Post,
    context: FtutterThreadContext,
    actions: FtutterPostActions,
    shorten: Boolean,
    rowTop: () -> Float
) {
    // あいもげ：ダイスの結果は太字、伏せ字は押すまで隠す。飾りのある本文は省略しない（伏せ字が見えないように）。
    val aimogeDecorations = remember(post.messageHtml) {
        com.valoser.futacha.shared.ui.board.aimogeTextDecorations(post.messageHtml, lineLength = { _, line -> line.length })
    }
    // Only hidden text keeps the whole body (a shortened body could cut a spoiler open); a dice result alone is
    // shortened as before (audit 2026-11-17 L5).
    @Suppress("NAME_SHADOWING") val shorten = shorten &&
        aimogeDecorations.none { it.kind == com.valoser.futacha.shared.ui.board.AimogeDecorationKind.SPOILER }
    var revealedSpoilers by remember(post.messageHtml) { mutableStateOf(emptySet<Int>()) }
    val colors = LocalFtutterColors.current
    // 行と色付きの本文は、画面の外へ出た行が戻ってきた時に作り直さないよう、本文・色ごとに覚えておく（再監査L29：速く
    // スクロールすると、行ごとに本文の行とリンクを作り直していた）。
    val bodyKey = FtutterBodyKey(post.messageHtml, shorten, post.isDeleted || post.isIsolated, colors)
    val cached = remember(bodyKey) { FtutterBodyCache.get(bodyKey) }
    val lines = remember(bodyKey) { cached?.first ?: ftutterBodyLines(post, shorten) }
    val query = context.query.trim()
    // 検索語に関係しない部分（色・引用・リンク）は検索語が変わっても作り直さず、強調だけを重ねる。
    val base = remember(bodyKey) { cached?.second ?: buildAnnotatedString {
            val anchors = ftutterAnchorTargets(post.messageHtml)
            // M11：赤字の行。省略した本文では使わない。
            val redLines = if (shorten) emptySet() else ftutterRedLines(post.messageHtml)
            // M12：引用の緑はHTMLの<font>に従う（行が合わない時は`>`で決める）。
            val quoteFontLines = if (shorten) null else ftutterQuoteFontLines(post.messageHtml, lines.size)
            lines.forEachIndexed { lineIndex, line ->
                if (lineIndex > 0) append("\n")
                val start = length
                val isQuote = ftutterIsQuoteLine(line)
                val color = when {
                    post.isDeleted || post.isIsolated -> colors.deleted
                    quoteFontLines?.let { lineIndex in it } ?: isQuote -> colors.quote
                    lineIndex in redLines -> androidx.compose.ui.graphics.Color(0xFFE00000)
                    else -> colors.text
                }
                append(line)
                addStyle(SpanStyle(color = color), start, length)
                if (isQuote) {
                    addStringAnnotation("quote", line, start, length)
                } else {
                    com.valoser.futacha.shared.classic.classicInlineLinksCached(
                        line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    ).filter { ftutterKeepsLink(it.url, anchors, ftutterLinksEveryUrl(post)) }.forEach { link ->
                        addStringAnnotation("url", link.url, start + link.start, start + link.endExclusive)
                        addStyle(SpanStyle(color = colors.link), start + link.start, start + link.endExclusive)
                    }
                }
            }
            com.valoser.futacha.shared.network.aimoge.aimogeInAppLinks(post.messageHtml, lines.joinToString("\n"))
                .forEach { (range, url) ->
                    addStringAnnotation("poll", url, range.first, range.last + 1)
                    addStyle(SpanStyle(color = colors.link), range.first, range.last + 1)
                }
        }
    }
    if (cached == null) androidx.compose.runtime.SideEffect { FtutterBodyCache.put(bodyKey, lines to base) }
    val diceColor = com.valoser.futacha.shared.ui.board.DiceColorState.color
    val text = remember(base, lines, query, colors, aimogeDecorations, revealedSpoilers, diceColor) {
        (if (query.isEmpty()) base else buildAnnotatedString {
            append(base)
            var start = 0
            lines.forEachIndexed { lineIndex, line ->
                if (lineIndex > 0) start += 1
                var from = 0
                while (true) {
                    val at = line.indexOf(query, from, ignoreCase = true)
                    if (at < 0) break
                    addStyle(SpanStyle(background = colors.highlight.copy(alpha = 0.4f)), start + at, start + at + query.length)
                    from = at + query.length
                }
                start += line.length
            }
        }).withAimogeDecorations(aimogeDecorations, revealedSpoilers, colors.text, diceColor = diceColor)
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    // 押した時の動作・位置は最新を使う（監査L2：本文が同じなら最初の動作のままで、更新の後に古いレス一覧で開いていた）。
    val currentActions by rememberUpdatedState(actions)
    val currentIndex by rememberUpdatedState(index)
    val currentRowTop by rememberUpdatedState(rowTop)
    // 引用・URL・投票・伏せ字は1つずつのリンク（共通の部品）。押す、キーボード、TalkBack のどれでも、そのリンクだけが動く。
    // 前は本文全体の座標で一番近い文字を取り、行の右の余白を押しても行末のリンクが開いた。
    val links = rememberBodyLinks(text, FTUTTER_LINK_TAGS, keepEveryFtutterLink) { link ->
        when (link.tag) {
            AIMOGE_SPOILER_TAG -> link.item.toIntOrNull()?.let { revealedSpoilers = toggleAimogeSpoiler(revealedSpoilers, it) }
            "quote" -> {
                // 引用のポップアップは、その引用の行の上に出す。
                val top = coords[0]?.takeIf { it.isAttached }?.let { c ->
                    val lineIndex = layout?.getLineForOffset(link.start) ?: 0
                    c.localToRoot(Offset(0f, layout?.getLineTop(lineIndex) ?: 0f)).y
                } ?: currentRowTop()
                currentActions.onQuoteTap(currentIndex, link.item, top)
            }
            else -> currentActions.onUrlTap(link.item)
        }
    }
    // リンクの上の長押しも、前と同じくレスの長押し。
    val onLinkLongPress = rememberBodyLongPress(links, { layout }, felt = false) { link ->
        link?.let { { currentActions.onPostLongPress(currentIndex) } }
    }
    BodyLinkTouches {
        Text(
            text = links.text,
            fontSize = context.design.resuContentFontSize.sp,
            onTextLayout = { layout = it },
            modifier = Modifier
                .onGloballyPositioned { coords[0] = it }
                .then(onLinkLongPress)
                .pointerInput(Unit) {
                    // リンクの外を押した時（リンクは自分の分を先に取る）。
                    detectTapGestures(
                        onTap = { currentActions.onPostTap(currentIndex, currentRowTop()) },
                        onLongPress = { currentActions.onPostLongPress(currentIndex) }
                    )
                }
                .aimogeHiddenTextSemantics(text, revealedSpoilers) { revealedSpoilers = it }
                .testTag("ftutter-post-body")
        )
    }
}

/**
 * [box] の大きさにする。広げる時は、置ける幅（本文の左右に置く時は [FTUTTER_SIDE_IMAGE_MAX_SHARE] まで）を超えず、縦横の比を保つ。
 * 幅を先に尋ねる親（メニューなど）の中でも使えるように、部品を分けて測る形（BoxWithConstraints）にはしない。
 */
internal fun Modifier.ftutterImageSize(box: FtutterImageBox, beside: Boolean): Modifier {
    if (!box.grows) return box.size(null).let { (width, height) -> size(width.dp, height.dp) }
    return layout { measurable, constraints ->
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth.toDp().value else null
        val (width, height) = box.size(room?.let { if (beside) it * FTUTTER_SIDE_IMAGE_MAX_SHARE else it })
        val widthPx = width.dp.roundToPx()
        val heightPx = height.dp.roundToPx()
        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(widthPx, heightPx))
        // 自分の大きさを答える：幅だけを尋ねられた時、中身の答えは 0 になる。
        layout(widthPx, heightPx) { placeable.place(0, 0) }
    }
}

/** レスの画像。OPは最大高さ500、他は300（[ftutterImageBox]）。タップでビューア、長押しは何もしない（原作どおり）。 */
@Composable
private fun FtutterPostImage(
    index: Int,
    post: Post,
    settings: FtutterThreadSettings,
    design: FtutterDesignSettings,
    actions: FtutterPostActions
) {
    val box = ftutterImageBox(post, index == 0, settings)
    val beside = settings.imagePosition == FtutterImagePosition.LEFT || settings.imagePosition == FtutterImagePosition.RIGHT
    val windowWidthPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val density = LocalDensity.current
    val alpha = if (settings.isPrivacy) (1.0 - design.privacyThread).toFloat() else 1f
    val currentImageActions by rememberUpdatedState(actions)
    val postPicturePx = with(density) {
        val (width, height) = box.size(windowWidthPx.toDp().value)
        ftutterImageTargetPx(box, width.dp.toPx(), height.dp.toPx(), usual = 500)
    }
    Box(
        Modifier.ftutterImageSize(box, beside)
            .pointerInput(index) { detectTapGestures(onTap = { currentImageActions.onImageTap(index) }, onLongPress = { currentImageActions.onImageLongPress(index) }) }
            .ftutterImageSemantics({ currentImageActions.onImageTap(index) }, { currentImageActions.onImageLongPress(index) }.takeIf { actions.imageLongPressOn })
            .testTag("ftutter-post-image")
    ) {
        FtutterThumbnail(
            thumbnailUrl = post.thumbnailUrl.orEmpty(),
            fullImageUrl = post.imageUrl,
            quality = if (index == 0) settings.opImageQuality else settings.imageQuality,
            targetSizePx = postPicturePx,
            contentDescription = "添付画像",
            modifier = Modifier.fillMaxSize().alpha(alpha)
        )
        FtutterMovingMark(post)
    }
}

/** 1レス目の画像（H7）：幅いっぱいに縦横比を保って出し、高さは「スレ画の最大高さ」まで（それを超える時は中央に寄せる）。 */
@Composable
private fun FtutterOpImage(post: Post, settings: FtutterThreadSettings, design: FtutterDesignSettings, actions: FtutterPostActions) {
    val box = ftutterImageBox(post, true, settings)
    val alpha = if (settings.isPrivacy) (1.0 - design.privacyThread).toFloat() else 1f
    val currentImageActions by rememberUpdatedState(actions)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val height = minOf(box.maxHeight, maxWidth.value / box.aspect)
        val width = height * box.aspect
        val postPicturePx = with(LocalDensity.current) { ftutterImageTargetPx(box, width.dp.toPx(), height.dp.toPx(), usual = 1000) }
        Box(
            Modifier.size(width.dp, height.dp)
                .pointerInput(0) { detectTapGestures(onTap = { currentImageActions.onImageTap(0) }, onLongPress = { currentImageActions.onImageLongPress(0) }) }
                .ftutterImageSemantics({ currentImageActions.onImageTap(0) }, { currentImageActions.onImageLongPress(0) }.takeIf { actions.imageLongPressOn })
                .testTag("ftutter-post-image")
        ) {
            FtutterThumbnail(
                thumbnailUrl = post.thumbnailUrl.orEmpty(),
                fullImageUrl = post.imageUrl,
                quality = settings.opImageQuality,
                targetSizePx = postPicturePx,
                contentDescription = "添付画像",
                modifier = Modifier.fillMaxSize().alpha(alpha)
            )
            FtutterMovingMark(post)
        }
    }
}

/** 引用・返信・IDのポップアップ（原作 TreeDialog2）。重ねて開き、Backと外側のタップで一番上の1枚だけ閉じる。 */
@Composable
internal fun FtutterPopupStack(
    layers: List<FtutterPopupLayer>,
    context: FtutterThreadContext,
    actions: FtutterPostActions,
    toolbarHeightDp: Int,
    onDismissTop: () -> Unit,
    onTopListState: (LazyListState) -> Unit = {}
) {
    val colors = LocalFtutterColors.current
    val density = LocalDensity.current
    // The veil's tap gesture outlives a composition: it closes through the newest callback.
    val latestOnDismissTop by androidx.compose.runtime.rememberUpdatedState(onDismissTop)
    @Suppress("UnusedBoxWithConstraintsScope") // lint only: kept as BoxWithConstraints so the layout pass is unchanged
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val topMargin = with(density) { 56.dp.toPx() } + WindowInsets.statusBars.getTop(density)
        val bottomMargin = with(density) { (toolbarHeightDp + 50).dp.toPx() }
        layers.forEachIndexed { level, layer ->
            // 原作は1枚ごとに下の画面を1段暗くする（M84）。
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = FTUTTER_POPUP_SCRIM_ALPHA)).testTag("ftutter-popup-scrim")
                    .then(if (level == layers.lastIndex) Modifier.pointerInput(Unit) { detectTapGestures { latestOnDismissTop() } }
                        // TalkBack (owner 2026-12-09): the top veil closes the popup, and the thread under it is no longer reached.
                        .semantics { onClick(label = "ポップアップを閉じる") { onDismissTop(); true } } else Modifier)
            )
            Layout(
                content = {
                    // Where the layer's posts stand now. One that left the thread is not in the popup any more.
                    val shown = remember(layer, context.posts) {
                        val at = HashMap<String, Int>()
                        context.posts.forEachIndexed { i, post -> if (post.id !in at) at[post.id] = i }
                        layer.items.mapNotNull { (id, depth) -> at[id]?.let { it to depth } }
                    }
                    val listState = rememberLazyListState()
                    if (level == layers.lastIndex) onTopListState(listState)
                    LaunchedEffect(layer) {
                        layer.highlight?.let { h ->
                            val at = shown.indexOfFirst { context.posts[it.first].id == h }
                            if (at > 0) listState.scrollToItem(at)
                        }
                    }
                    LazyColumn(
                        state = listState,
                        // 原作：端から端までの四角い板に細い枠（H1）。
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, colors.highlight)
                            .background(colors.popUp)
                            .testTag("ftutter-popup")
                    ) {
                        uniqueItems(shown, key = { context.posts[it.first].id }) { (index, depth) ->
                            // ポップアップでは、隠したレスは表示形式に関係なく置換行にする（原作）。
                            val isDeleted = index in context.hidden.deleted
                            val isNg = index in context.hidden.ng || index in context.hidden.removed
                            if (!layer.forceShow && (isDeleted || isNg)) {
                                FtutterHiddenRowView(index, depth, context.design, isNg = !isDeleted, shownNumber = context.posts.getOrNull(index)?.displayNumber ?: index) { anchor -> actions.onHiddenTap(index, anchor) }
                            } else {
                                FtutterPostView(index, depth, context, actions, highlighted = layer.highlight != null && layer.highlight == context.posts[index].id, inPopup = true)
                            }
                        }
                    }
                }
            ) { measurables, constraints ->
                val maxHeight = (constraints.maxHeight - topMargin - bottomMargin).toInt().coerceAtLeast(100)
                val placeable = measurables.first().measure(Constraints(0, constraints.maxWidth, 0, maxHeight))
                // タップした所のすぐ上に下端を合わせ、上に収まらなければ上詰め（原作の候補B→候補A）。返信数の一覧と2枚目からは上詰め。
                val y = ftutterPopupTop(level, layer.anchorTop, placeable.height, topMargin, layer.pinTop)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(0, y.toInt())
                }
            }
        }
    }
}

/** 本文のリンクにする印（伏せ字は共通の部品が先に取る）。前に押した時と同じく、引用、投票、URL の順。 */
private val FTUTTER_LINK_TAGS = listOf("quote", "poll", "url")

private val keepEveryFtutterLink: (BodyLink) -> Boolean = { true }
