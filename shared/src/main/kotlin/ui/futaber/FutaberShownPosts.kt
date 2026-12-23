package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.PictureNgInput
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.classic.awaitMayLeaveTheScreen
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The posts hidden in a thread of ふたばー: the one rule the screen draws by and the reading aloud asks. With [chain] on,
 * whoever replies to a hidden post is hidden too.
 */
internal fun futaberHiddenPosts(
    byRules: Set<String>,
    byPictures: Set<String>,
    byAi: Set<String>,
    chain: Boolean,
    replyIndex: () -> Map<String, List<Post>>,
): Set<String> {
    val base = futaberHiddenWithAi(byRules, byPictures, byAi)
    return if (chain && base.isNotEmpty()) futaberNgChain(base, replyIndex()) else base
}

/**
 * The posts whose picture looks like a registered NG image, as the hashes arrive. One judging runs for one page and one
 * set of rules, whoever asks for it (the screen, the reading waiting for new posts): each fetched the pictures itself.
 * Used from the main thread only.
 */
internal class FutaberPictureNg {
    /** The answers for the last page judged; what they hide goes on being hidden until those of the next page come. */
    var verdicts by mutableStateOf<PictureVerdicts?>(null)
        private set
    val hidden: Set<String> get() = verdicts?.hidden.orEmpty()

    private class Judging(val page: ThreadPage?, val rules: List<ClassicNgRule>, val threshold: Int, val work: Deferred<Unit>)
    private var judging: Judging? = null

    /** Starts judging [page], or joins the judging already going on (or done) for the same. The one before it stops. */
    @Suppress("TooGenericExceptionCaught") // any failure is logged and what was found stays; a cancellation is rethrown
    fun judge(
        scope: CoroutineScope,
        page: ThreadPage?,
        rules: List<ClassicNgRule>,
        threshold: Int,
        collect: suspend (ThreadPage, onUpdate: suspend (PictureVerdicts) -> Unit) -> Unit,
    ): Deferred<Unit> {
        judging?.takeIf { it.page === page && it.rules == rules && it.threshold == threshold && !it.work.isCancelled }?.let { return it.work }
        judging?.work?.cancel()
        val work = scope.async {
            val input = PictureNgInput(page?.posts.orEmpty(), rules, threshold)
            if (page == null || rules.isEmpty()) { verdicts = PictureVerdicts.allShown(input); return@async }
            try {
                collect(page) { found ->
                    currentCoroutineContext().ensureActive() // a judging that was replaced tells nothing more
                    verdicts = found
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // What was found so far stays hidden, and nothing more is told apart for this page: the posts with a
                // picture not judged are left out of what goes out, without anyone waiting for them. The next page asks again.
                val before = verdicts
                val undecided = if (before?.input == input) before.undecided else
                    page.posts.filter { it.imageUrl != null || it.thumbnailUrl != null || it.attachments.isNotEmpty() }.mapTo(HashSet()) { it.id }
                verdicts = PictureVerdicts(input, before?.hidden.orEmpty(), undecided - before?.hidden.orEmpty(), ended = true)
                Logger.w("FutaberPictureNg", "Judging the pictures stopped: ${error.message}")
            }
        }
        judging = Judging(page, rules, threshold, work)
        return work
    }
}

/** Waits until the pictures are judged, also when the judging waited for was replaced by one of a newer page. */
internal suspend fun futaberAwaitJudged(judging: () -> Deferred<Unit>) {
    while (true) {
        val work = judging()
        try {
            return work.await()
        } catch (@Suppress("SwallowedException") replaced: CancellationException) { // the judging's; the caller's own is thrown below
            currentCoroutineContext().ensureActive()
            if (judging() === work) return
        }
    }
}

/** What hides posts at the moment, as the screen holds it. */
internal class FutaberHidingNow(
    val ngDisabled: Boolean,
    val prepared: FutaberNgPrepared,
    val pictures: PictureVerdicts?,
    val pictureRules: List<ClassicNgRule>,
    val pictureThreshold: Int,
    val byAi: Set<String>,
    val chain: Boolean,
    val hideDeletedRows: Boolean,
) {
    val byPictures: Set<String> get() = pictures?.hidden.orEmpty()

    /** What the pictures of [posts] are to have been judged by. */
    fun pictureInput(posts: List<Post>): PictureNgInput = PictureNgInput(posts, pictureRules, pictureThreshold)
}

/**
 * Whether a post is shown at the moment, worked out when asked from the page and the rules themselves: with the screen
 * off nothing is drawn, so the rows the screen last made may be older than the page.
 */
internal class FutaberShownPosts(private val page: () -> ThreadPage?, private val hiding: () -> FutaberHidingNow) {
    private var ng: FutaberNgSnapshot? = null
    private var replies: Pair<List<Post>, Map<String, List<Post>>>? = null

    /**
     * The post as it is now; null when it is gone from the thread, deleted from the list or hidden, and when its picture
     * is not judged in time or cannot be (the voice says nothing the screen may be about to hide).
     */
    suspend fun shownNow(postId: String): Post? {
        while (true) {
            val posts = page()?.posts ?: return null
            val now = hiding()
            val post = posts.firstOrNull { it.id == postId } ?: return null
            if (now.hideDeletedRows && (post.isDeleted || post.isIsolated)) return null
            if (now.ngDisabled) return post
            val earlier = ng
            val current = earlier?.takeIf { it.posts === posts && it.prepared === now.prepared } ?: run {
                val context = currentCoroutineContext()
                val hidden = withContext(AppDispatchers.parsing) { futaberNgResolve(earlier, posts, now.prepared) { context.ensureActive() } }
                FutaberNgSnapshot(posts, now.prepared, hidden).also { ng = it }
            }
            val decided = awaitMayLeaveTheScreen(postId, { hiding().pictures }, { hiding().pictureInput(page()?.posts.orEmpty()) })
            val index = replies?.takeIf { it.first === posts }?.second ?: if (!now.chain) emptyMap() else
                withContext(AppDispatchers.parsing) { futaberReplyIndex(posts) }.also { replies = posts to it }
            // The page or the rules changed while this was worked out: again, with what is there now.
            val after = hiding()
            if (page()?.posts !== posts || after.prepared !== now.prepared || after.ngDisabled != now.ngDisabled || after.chain != now.chain) continue
            return post.takeUnless { !decided || postId in futaberHiddenPosts(current.hidden, after.byPictures, after.byAi, after.chain) { index } }
        }
    }
}
