@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A search's result address that the search screen does not open. */
internal class ToshiakiSearchResultUrlRefused : IllegalArgumentException("画像検索結果のURLが不正です")

/** The search screen's result for [url], or [ToshiakiSearchResultUrlRefused]. */
internal fun toshiakiSearchResultOf(url: String, title: String): Result<ToshiakiImageSearchResult> =
    if (isCompatReverseSearchBrowserUrl(url)) Result.success(ToshiakiImageSearchResult.RemoteUrl(title, url))
    else Result.failure(ToshiakiSearchResultUrlRefused())

/**
 * The image searches of one screen and the result they show: the only holder of that result. Newest asked first: a
 * search asked for later ([start], [stop]), a result found at once ([show]) or closing what is shown ([close]) ends the
 * search under way, and only the newest search's answer is shown or told, its failure too. Before, each search was a job
 * of its own that set the shown result when it ended: a slow search of image A answered after the search of image B
 * and replaced it, or opened after B's result was closed.
 *
 * Started, shown and closed on the main thread (the screen's scope), so a check of "still the newest" and the showing
 * are one step.
 */
@Stable
internal class ToshiakiImageSearches {
    private val shownState = mutableStateOf<ToshiakiImageSearchResult?>(null)

    /** The result shown now, or null. Set only here. */
    val shown: ToshiakiImageSearchResult? get() = shownState.value

    private var running: Job? = null
    private var asked = 0L

    /**
     * Runs [search] on [scope] as the newest search; the one under way ends. Its answer is shown and handed to [onEnd]
     * only while no search, result or close came after it.
     */
    fun start(
        scope: CoroutineScope,
        search: suspend () -> Result<ToshiakiImageSearchResult>,
        onEnd: (Result<ToshiakiImageSearchResult>) -> Unit,
    ): Job {
        val number = askNew()
        val job = scope.launch {
            val found = runSuspendCatchingPreservingCancellation { search() }.getOrElse { Result.failure(it) }
            if (asked != number) return@launch
            running = null
            // The failure is told through onEnd; only a success changes what is shown.
            found.getOrNull()?.let { shownState.value = it }
            onEnd(found)
        }
        if (asked == number && !job.isCompleted) running = job
        return job
    }

    /** A result found at once (an address built here): it is shown, and the search under way ends. */
    fun show(found: Result<ToshiakiImageSearchResult>): Result<ToshiakiImageSearchResult> {
        val _ = askNew()
        // The failure goes back to the caller, which tells it; only a success changes what is shown.
        found.getOrNull()?.let { shownState.value = it }
        return found
    }

    /** What is shown is closed, and the search under way ends: neither opens later. */
    fun close() {
        val _ = askNew()
        shownState.value = null
    }

    /** A new search was asked for but does not start (the picture cannot be searched): the one under way ends. */
    fun stop() {
        val _ = askNew()
    }

    private fun askNew(): Long {
        running?.cancel()
        running = null
        return ++asked
    }
}

/** A search whose result address is built here: shown at once, or told why not. */
internal fun ToshiakiImageSearches.showBuilt(url: String?, title: String, tell: (String?) -> Unit) {
    if (url == null) {
        stop()
        tell("検索する画像がありません")
        return
    }
    show(toshiakiSearchResultOf(url, title)).onFailure { tell(it.message) }
}

/**
 * A search that sends the picture away: told as [sending], then shown (and the notice cleared) or told why not
 * ([failed]), only while it is still the newest.
 */
internal fun ToshiakiImageSearches.send(
    scope: CoroutineScope,
    tell: (String?) -> Unit,
    sending: String,
    failed: (Throwable) -> String,
    search: suspend () -> Result<ToshiakiImageSearchResult>,
) {
    tell(sending)
    val _ = start(scope, search) { ended ->
        ended.onSuccess { tell(null) }.onFailure { tell(failed(it)) }
    }
}

/** A search's result address as the search screen's result (refused when it does not open it). */
internal fun Result<String>.asSearchResult(title: String): Result<ToshiakiImageSearchResult> =
    fold({ toshiakiSearchResultOf(it, title) }, { Result.failure(it) })

/** The Google and Lens searches of one picture ([mediaUrl]), the same in every screen. */
internal fun searchToshiakiGoogleImage(
    mode: ToshiakiGoogleImageSearchMode,
    mediaUrl: String?,
    httpClient: FutachaHttp?,
    searches: ToshiakiImageSearches,
    scope: CoroutineScope,
    tell: (String?) -> Unit,
) {
    if (mediaUrl == null || !isCompatImageSearchableMediaUrl(mediaUrl)) {
        searches.stop()
        tell("WebM・MP4は検索できません")
        return
    }
    fun sendFile(noClient: String, sending: String, failed: String, search: suspend (FutachaHttp) -> Result<String>) {
        val client = httpClient
        if (client == null) {
            searches.stop()
            tell(noClient)
            return
        }
        searches.send(scope, tell, sending, { it.toCompatUserMessage(failed) }) {
            runCompatImageSearchCall { search(client) }.asSearchResult(mode.label)
        }
    }
    when (mode) {
        ToshiakiGoogleImageSearchMode.LEGACY -> searches.showBuilt(buildCompatGoogleImageSearchUrl(mediaUrl), mode.label, tell)
        ToshiakiGoogleImageSearchMode.GOOGLE_FILE -> sendFile(
            "Google画像検索の通信機能を初期化できませんでした", "Google画像検索に画像を送信中…", "Google画像検索に失敗しました"
        ) { searchCompatGoogleClassicFile(it, mediaUrl) }
        ToshiakiGoogleImageSearchMode.LENS_URL -> searches.showBuilt(buildCompatGoogleLensUrl(mediaUrl), mode.label, tell)
        ToshiakiGoogleImageSearchMode.LENS_FILE -> sendFile(
            "Google Lensの通信機能を初期化できませんでした", "Google Lensに画像を送信中…", "Google Lens検索に失敗しました"
        ) { searchCompatGoogleLensFile(it, mediaUrl) }
    }
}

/** The search of one picture by a configured target that sends it ([searchCompatImageFileTarget]). */
internal fun searchToshiakiFileTargetImage(
    target: ToshiakiImageSearchTarget,
    mediaUrl: String?,
    httpClient: FutachaHttp?,
    searches: ToshiakiImageSearches,
    scope: CoroutineScope,
    tell: (String?) -> Unit,
) {
    if (mediaUrl == null || !isCompatImageSearchableMediaUrl(mediaUrl)) {
        searches.stop()
        tell("WebM・MP4は検索できません")
        return
    }
    val client = httpClient
    if (client == null) {
        searches.stop()
        tell("画像検索の通信機能を初期化できませんでした")
        return
    }
    searches.send(scope, tell, "${target.label}に画像を送信中…", { it.toCompatUserMessage("${target.label}に失敗しました") }) {
        runCompatImageSearchCall { searchCompatImageFileTarget(client, target, mediaUrl) }
    }
}

/** The search of one picture by a configured target whose result address is built here. */
internal fun searchToshiakiUrlTargetImage(
    target: ToshiakiImageSearchTarget,
    mediaUrl: String?,
    searches: ToshiakiImageSearches,
    tell: (String?) -> Unit,
) {
    if (mediaUrl == null || !isCompatImageSearchableMediaUrl(mediaUrl)) {
        searches.stop()
        tell("WebM・MP4は検索できません")
        return
    }
    searches.showBuilt(buildCompatImageSearchTargetUrl(target, mediaUrl), target.label, tell)
}

/** The ascii2d search of one picture (registered and with a valid address: the caller asks to register otherwise). */
internal fun searchToshiakiAscii2dImage(
    endpoint: String,
    mediaUrl: String,
    client: FutachaHttp,
    searches: ToshiakiImageSearches,
    scope: CoroutineScope,
    tell: (String?) -> Unit,
) {
    searches.send(scope, tell, "二次元画像検索中…", {
        toshiakiAscii2dFailureMessage(it.toCompatUserMessage("二次元画像検索に失敗しました"), endpoint)
    }) {
        runCompatImageSearchCall { searchCompatAscii2d(client, endpoint, mediaUrl) }.asSearchResult("二次元画像類似検索")
    }
}
