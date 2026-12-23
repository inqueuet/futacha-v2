package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.getValue
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPalette
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import kotlinx.coroutines.flow.first

/**
 * What the shared image gallery and viewer need besides the thread itself. The
 * ふたばー runtime hands it over; without a compatibility store there is no gallery.
 */
internal class FutaberMediaServices(
    val store: ClassicStore,
    val httpClient: FutachaHttp?,
    val fileSystem: FileSystem?,
    val cookieRepository: CookieRepository?
)

/**
 * The gallery and viewer are shared screens that read their colours from a
 * [ToshiakiPalette]. This maps the ふたばー roles onto it, so every text role of
 * the shared screens keeps the contrast the ふたばー theme guarantees.
 */
internal fun futaberMediaPalette(colors: FutaberColors): ToshiakiPalette = ToshiakiPalette(
    chrome = colors.bar,
    chromeContent = colors.icon,
    statusBarChrome = colors.bar,
    background = colors.background,
    divider = colors.separator,
    text = colors.body,
    headerSubject = colors.accent,
    headerAuthor = colors.quote,
    headerEmail = colors.link,
    headerSelfPost = colors.link,
    headerSelfQuote = colors.quote,
    headerQuoteAdd = colors.quote,
    headerSubtext = colors.meta,
    identityTotal = colors.accent,
    saidane = colors.accent,
    saidaneMax = colors.accent,
    fileName = colors.link,
    bodyLink = colors.link,
    bodyQuote = colors.quote,
    bodyDropSoon = colors.accent,
    bodyIp = colors.link,
    bodyErased = colors.meta,
    menuSurface = colors.bar,
    dialogSurface = colors.bar,
    uiPrimaryText = colors.body,
    uiSecondaryText = colors.meta,
    searchResultBackground = colors.fill,
    searchTextHighlight = colors.fill,
    accent = colors.link,
    inputCursor = colors.link,
    closedThreadUndoAction = colors.link,
    loadingIcon = colors.accent,
    loadingProgress = colors.accent
)

/**
 * The shared screens are keyed by a tab. ふたばー keeps no such tab for a thread that is just
 * open, so this one is only built for the screens and is never stored.
 */
internal fun futaberMediaTab(board: BoardSummary, ref: FutaberThreadRef, snapshotRevision: Long): ClassicTab {
    val url = futaberCompatThreadUrl(board, ref.threadId)
    return ClassicTab(
        key = compatTabKey(url),
        canonicalUrl = url,
        originalUrl = url,
        boardKey = futaberCompatBoardKey(board),
        boardName = board.name,
        threadNo = ref.threadId,
        title = ref.title,
        thumbnailUrl = ref.thumbnailUrl.ifBlank { null },
        replyCount = ref.replyCount,
        checkedReplyCount = ref.replyCount,
        insertedAtEpochMillis = 0L,
        contentUpdatedAtEpochMillis = 0L,
        snapshotRevision = snapshotRevision
    )
}

/** Posts that carry an image or a video; zero keeps the gallery entry disabled. */
internal fun futaberMediaPostCount(posts: List<Post>): Int = posts.count { !it.imageUrl.isNullOrBlank() }

/**
 * Where the picture list goes back to from the viewer: the picture with [identity] in the list as it is now (a refresh
 * or an NG behind the viewer can have moved it), else the viewer's [index] when it is still in the list.
 */
internal fun futaberGalleryFocusIndex(identities: List<String>, identity: String?, index: Int?): Int? {
    identity?.let { wanted -> identities.indexOf(wanted).takeIf { it >= 0 }?.let { return it } }
    return index?.takeIf { it in identities.indices }
}

/**
 * Brings the picture last seen in the viewer ([target]) into the list shown again, unless it is on screen already.
 * [onDone] is called once it is there: a target taken back before the wait stopped this effect (its own key had
 * changed), and the list stayed where it was before the viewer.
 */
@androidx.compose.runtime.Composable
internal fun FutaberGalleryFocusEffect(state: androidx.compose.foundation.lazy.grid.LazyGridState, target: Int?, onDone: () -> Unit) {
    val done by androidx.compose.runtime.rememberUpdatedState(onDone)
    androidx.compose.runtime.LaunchedEffect(state, target) {
        if (target == null) return@LaunchedEffect
        // Laid out first, so a picture already on screen does not move the list.
        androidx.compose.runtime.snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        com.valoser.futacha.shared.util.scrollUnlessHeld {
            if (!futaberGridItemFullyVisible(state, target)) state.scrollToItem(target)
        }
        done()
    }
}

/** Whether item [index] of the grid is wholly on screen (a picture cut at the edge is scrolled to). */
internal fun futaberGridItemFullyVisible(state: androidx.compose.foundation.lazy.grid.LazyGridState, index: Int): Boolean {
    val info = state.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    return item.offset.y >= info.viewportStartOffset && item.offset.y + item.size.height <= info.viewportEndOffset
}
