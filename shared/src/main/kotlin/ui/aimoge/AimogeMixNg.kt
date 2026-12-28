@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.buildCompatThreadNgRuleIndex
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.matchesCompatThreadNg
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.mix.MixEntry
import com.valoser.futacha.shared.mix.MixEntryKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.aimoge.AimogeMixRow
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.board.mix.MixModePolicy
import com.valoser.futacha.shared.ui.board.mix.calculateMixCatalogProjection
import com.valoser.futacha.shared.ui.board.mix.mixCatalogNgEnabled
import com.valoser.futacha.shared.ui.board.mix.mixEntriesWithoutPhashNg
import com.valoser.futacha.shared.ui.board.mix.mixImageNgThreshold
import com.valoser.futacha.shared.ui.ftutter.FtutterExtension
import com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher
import com.valoser.futacha.shared.ui.ftutter.ftutterMixEntries
import com.valoser.futacha.shared.ui.ftutter.parseFtutterExtensions
import com.valoser.futacha.shared.ui.ftutter.parseFtutterHiddenThreads
import com.valoser.futacha.shared.ui.ftutter.parseFtutterNgList
import com.valoser.futacha.shared.ui.futaber.futaberSharedNgMatcher
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.toshiaki.ImagePhashFetch
import com.valoser.futacha.shared.ui.toshiaki.findImagePhashes
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgApplyEnabled
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgFilterRules
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCommonNgFtutterRules
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPhashImageUrl
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/** Where the window reads the NG of the mode it is opened in. Read only while the window is open. */
internal class AimogeMixNg(val store: ClassicStore, val stateStore: AppStateStore?, val policy: MixModePolicy)

/** The mode's NG under every mode's root ([com.valoser.futacha.shared.ui.privacy.PrivacyModeHost]); null only where no mode runs. */
internal val LocalAimogeMixNg = staticCompositionLocalOf<AimogeMixNg?> { null }

/** The NG as it is now, all of it read at once: a window that judged by half of it would show what the rest hides. */
internal data class AimogeMixNgLists(
    val policy: MixModePolicy, val rules: List<ClassicNgRule>, val preferences: Map<String, String>,
    /** The words every mode shares: of thread titles, and of posts. */
    val catalogWords: List<String>, val postWords: List<String>
) {
    val commonOn: Boolean = if (policy == MixModePolicy.FTUTTER) FtutterExtension.COMMON_NG in parseFtutterExtensions(preferences) else toshiakiCommonNgApplyEnabled(preferences)
    val postNgOn: Boolean = policy == MixModePolicy.FTUTTER || preferences.classicPreferenceValue("thread", "threadNg", "NG機能") != "OFF"
}

/** A row of the window as the まとめカタログ knows a thread; a found reply says nothing of its thread but which one it is. */
private fun AimogeMixRow.asEntry(): MixEntry {
    val board = "https://nijiurachan.net/b/$slug/"
    return MixEntry(
        board = BoardSummary(id = board, name = slug, category = "", url = board, description = ""),
        item = CatalogItem(
            id = threadId, threadUrl = threadUrl, title = text.takeUnless { isFoundReply }, thumbnailUrl = thumbnailUrl.takeUnless { isFoundReply },
            fullImageUrl = null, replyCount = replyCount ?: 0
        ),
        // The row's own key: two found posts of one thread are two rows.
        key = MixEntryKey(board, key), createdAtMillis = null, createdAtEstimated = false, serverRank = 0, serverCount = 0
    )
}

private val AimogeMixRow.isFoundReply: Boolean get() = postSeq != null && postSeq != 0

private fun AimogeMixRow.asPost() = Post(
    id = postSeq?.toString().orEmpty(), author = null, subject = null, timestamp = "",
    messageHtml = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>"),
    imageUrl = null, thumbnailUrl = thumbnailUrl
)

/**
 * The rows of [rows] that [lists] leave, by the same rules the mode's own screens use: a thread (live, archived, or found
 * by its opening post) as a row of the mode's まとめカタログ, and a found reply as a post of its thread, which goes with a
 * hidden thread too. [phashes] are the picture hashes known so far, by the row's key.
 */
internal suspend fun aimogeMixRowsWithoutNg(rows: List<AimogeMixRow>, lists: AimogeMixNgLists, phashes: Map<String, String>): List<AimogeMixRow> = withContext(AppDispatchers.parsing) {
    val job = currentCoroutineContext()
    val checkpoint = { job.ensureActive() }
    val ftutterRules = parseFtutterNgList(lists.preferences[FtutterKeys.NG_LIST])
    val byThread = calculateMixCatalogProjection(
        rows.map { it.asEntry() }, lists.rules, lists.catalogWords, lists.preferences, lists.policy,
        catalogWordNgEnabled = lists.policy != MixModePolicy.FTUTTER || lists.commonOn,
        projectEntries = { entries ->
            if (lists.policy != MixModePolicy.FTUTTER) entries else ftutterMixEntries(
                entries, ftutterRules, parseFtutterHiddenThreads(lists.preferences[FtutterKeys.HIDDEN_THREADS]).toSet(),
                if (lists.commonOn) lists.catalogWords else emptyList(), checkpoint
            )
        },
    )
    val threshold = mixImageNgThreshold(lists.preferences, lists.policy)
    val pictureRules = if (mixCatalogNgEnabled(lists.preferences, lists.policy)) lists.rules.filter { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH } else emptyList()
    val foundReplies = rows.filter { it.isFoundReply }.associateBy { it.key }
    val ofThreads = byThread.filter { it.key.threadId !in foundReplies }
        .mapNotNull { entry -> phashes[entry.key.threadId]?.let { entry.key.asString() to it } }.toMap()
    val left = mixEntriesWithoutPhashNg(byThread, pictureRules, ofThreads, threshold, checkpoint).mapTo(HashSet()) { it.key.threadId }
    val hiddenReplies = if (lists.postNgOn) hiddenReplies(foundReplies.values.filter { it.key in left }, lists, phashes, threshold, checkpoint) else emptySet()
    rows.filter { it.key in left && it.key !in hiddenReplies }
}

private fun hiddenReplies(rows: List<AimogeMixRow>, lists: AimogeMixNgLists, phashes: Map<String, String>, threshold: Int, checkpoint: () -> Unit): Set<String> {
    if (rows.isEmpty()) return emptySet()
    val sharedOn = lists.commonOn || lists.policy == MixModePolicy.FUTACHA || lists.policy == MixModePolicy.FUTABER
    val rules = buildList {
        if (lists.policy == MixModePolicy.FTUTTER) addAll(lists.rules.filter { it.kind == ClassicNgKind.THREAD_POST_NO || it.kind == ClassicNgKind.THREAD_IMAGE_PHASH })
        else addAll(lists.rules)
        if (sharedOn) addAll(toshiakiCommonNgFilterRules(emptyList(), lists.postWords, emptyList()))
        if (lists.policy == MixModePolicy.COMPAT && lists.commonOn) addAll(toshiakiCommonNgFtutterRules(lists.preferences[FtutterKeys.NG_LIST]))
    }
    val hidden = HashSet<String>()
    for ((board, ofBoard) in rows.groupBy { it.slug }) {
        val boardUrl = "https://nijiurachan.net/b/$board/"
        val matcher = when (lists.policy) {
            MixModePolicy.FTUTTER -> FtutterNgMatcher(parseFtutterNgList(lists.preferences[FtutterKeys.NG_LIST]), boardUrl)
            MixModePolicy.FUTABER -> futaberSharedNgMatcher(lists.preferences[FtutterKeys.NG_LIST], lists.commonOn, boardUrl)
            MixModePolicy.FUTACHA, MixModePolicy.COMPAT -> null
        }
        for ((threadUrl, ofThread) in ofBoard.groupBy { it.threadUrl }) {
            val tabKey = compatTabKey(threadUrl)
            val index = buildCompatThreadNgRuleIndex(rules, tabKey, compatBoardKey(boardUrl))
            for (row in ofThread) {
                checkpoint()
                val post = row.asPost()
                val snapshot = ThreadPage(threadId = row.threadId, boardTitle = null, expiresAtLabel = null, deletedNotice = null, posts = listOf(post))
                    .toCompatThreadSnapshot(tabKey, 0).posts.single()
                if (snapshot.matchesCompatThreadNg(index, listOfNotNull(phashes[row.key]), threshold) || matcher?.hidesPost(post, checkpoint) == true) hidden += row.key
            }
        }
    }
    return hidden
}

/** What the window may show of its rows. */
internal sealed interface AimogeMixShown {
    /** The NG (or rows just read) is not judged yet; [before] are the rows judged so far, still fine to show. */
    data class Judging(val before: List<AimogeMixRow>) : AimogeMixShown
    data class Rows(val rows: List<AimogeMixRow>, val hidden: Int) : AimogeMixShown
    data object Failed : AimogeMixShown
}

/**
 * [rows] without what the mode's NG hides. A row is never shown before it was judged. Pictures whose hash is not known
 * yet are fetched, and their rows go as the hashes come, as in the mode's catalogs.
 */
@Composable
internal fun rememberAimogeMixShown(rows: List<AimogeMixRow>): AimogeMixShown {
    val ng = LocalAimogeMixNg.current ?: return AimogeMixShown.Rows(rows, 0)
    val told = remember(ng) {
        val words = ng.stateStore?.observedCatalogNgWords ?: flowOf(emptyList())
        val postWords = ng.stateStore?.observedNgWords ?: flowOf(emptyList())
        combine(ng.store.ngRules, ng.store.preferences, words, postWords) { rules, preferences, ofCatalogs, ofPosts -> AimogeMixNgLists(ng.policy, rules, preferences, ofCatalogs, ofPosts) }
            .distinctUntilChanged()
    }
    val lists by told.collectAsStateWithLifecycle(null)
    val loader = LocalFutachaImageLoader.current
    val shown by produceState<AimogeMixShown>(AimogeMixShown.Judging(emptyList()), ng, rows, lists) {
        val now = lists
        // Rules added while the window is open count at once, for the rows shown before too.
        val before = when (val last = value) {
            is AimogeMixShown.Rows -> last.rows
            is AimogeMixShown.Judging -> last.before
            AimogeMixShown.Failed -> emptyList()
        }
        val keys = rows.mapTo(HashSet()) { it.key }
        val stillFine = before.filter { it.key in keys }
        value = AimogeMixShown.Judging(stillFine)
        if (now == null) return@produceState
        runSuspendCatchingPreservingCancellation {
            suspend fun judge(hashes: Map<String, String>) {
                val left = aimogeMixRowsWithoutNg(rows, now, hashes)
                value = AimogeMixShown.Rows(left, rows.size - left.size)
            }
            val pictures = if (now.rules.none { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH || it.kind == ClassicNgKind.THREAD_IMAGE_PHASH }) emptyList()
                else rows.mapNotNull { row -> toshiakiPhashImageUrl(null, row.thumbnailUrl)?.let { row.key to it } }
            if (pictures.isEmpty()) judge(emptyMap())
            else findImagePhashes(AimogeSharedClient.http(), ng.store, "AimogeMix", pictures, fetch = ImagePhashFetch(cachedImageLoader = loader)) { judge(it.hashes) }
        }.onFailure { failure ->
            Logger.e("AimogeMix", "The NG could not be applied", failure)
            if (value !is AimogeMixShown.Rows) value = AimogeMixShown.Failed
        }
    }
    return shown
}
