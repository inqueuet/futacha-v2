package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.classic.toThreadPage
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * Where the copy of a thread kept on this device is looked for: the saved and auto-saved threads, and the body every mode
 * keeps of a thread it read. The one reader of it, so that a thread read in one mode opens in all of them.
 */
internal class DeviceThreadCopy(
    private val threadId: String,
    private val threadUrl: () -> String,
    private val lookup: OfflineThreadLookupContext,
    private val fileSystem: FileSystem?,
    private val sources: List<OfflineThreadSource>,
    private val store: ClassicStore?,
    private val onWarning: (String) -> Unit = {},
) {
    private suspend fun shared(): OfflineThreadPageCandidate? {
        val bodies = store ?: return null
        val url = canonicalizeSiteThreadUrlAsLegacy(threadUrl())?.canonicalUrl ?: return null
        return runSuspendCatchingPreservingCancellation {
            bodies.loadThreadSnapshotByCanonicalUrl(url)?.let { body ->
                OfflineThreadPageCandidate(body.toThreadPage(threadId), body.fetchedAtEpochMillis, savedFileByOriginalUrl = emptyMap())
            }
        }.onFailure { error -> onWarning("共有スレキャッシュの読み込みに失敗しました: ${error.message}") }.getOrNull()
    }

    /**
     * The newest copy, null when there is none. A failure to read the saved files is thrown. With [webAddresses] its pictures
     * keep the addresses they had on the web, for a screen whose actions (save, search, share) take only those.
     */
    suspend fun load(webAddresses: Boolean = false, onBoardMismatch: (SavedThreadMetadata) -> Unit = {}): ThreadPage? =
        withContext(AppDispatchers.io) {
            val saved = loadOfflineThreadPageCandidate(threadId, lookup, fileSystem, sources, onBoardMismatch)
            chooseNewestOfflineThreadPage(if (webAddresses) saved?.withWebAddresses() else saved, shared())
        }
}

private fun OfflineThreadPageCandidate.withWebAddresses(): OfflineThreadPageCandidate {
    val webByFile = savedFileByOriginalUrl.entries.associate { (web, file) -> file to web }
    fun web(url: String?): String? = url?.let { webByFile[it] ?: it }
    return copy(
        page = page.copy(posts = page.posts.map { post ->
            post.copy(
                imageUrl = web(post.imageUrl), thumbnailUrl = web(post.thumbnailUrl),
                attachments = post.attachments.map { it.copy(url = webByFile[it.url] ?: it.url, thumbnailUrl = web(it.thumbnailUrl)) }
            )
        }),
        savedFileByOriginalUrl = emptyMap()
    )
}

/**
 * Keeps [page], just read from the board, as the body every mode opens the thread from once it is gone. ふたばー風 and
 * ふたったー風 kept none, so a thread read there had nothing on the device to show. No tab, count or history changes.
 */
internal suspend fun keepDeviceThreadCopy(store: ClassicStore, threadUrl: String, boardName: String, title: String, page: ThreadPage) {
    val url = canonicalizeSiteThreadUrlAsLegacy(threadUrl)?.canonicalUrl ?: return
    val kept = store.loadThreadSnapshotByCanonicalUrl(url)
    // A page cut short never takes the place of a fuller one.
    if (page.posts.isEmpty() || (page.isTruncated && kept != null && kept.posts.size >= page.posts.size)) return
    val now = Clock.System.now().toEpochMilliseconds()
    val body = withContext(AppDispatchers.parsing) {
        page.toCompatThreadSnapshot(compatTabKey(url), now)
            .takeIf { it != kept?.copy(revision = it.revision, fetchedAtEpochMillis = it.fetchedAtEpochMillis) }
    } ?: return
    // A newer page of the thread stored meanwhile stays (Stale), and an address no body is kept for (Unusable) has none.
    val _ = store.saveSharedThreadSnapshot(url, threadUrl, boardName, title, page.posts.first().thumbnailUrl, body, TabReplyCount.Kept)
}

/** The archives were asked for a thread that is gone, and did not answer: whether they have it is not known. */
internal class ThreadArchivesSilentException(boardSaid: Throwable) : Exception("過去ログから応答がありません", boardSaid)

internal const val THREAD_ARCHIVES_SILENT_MESSAGE = "スレッドは落ちています。過去ログから応答がありません。もう一度お試しください"
