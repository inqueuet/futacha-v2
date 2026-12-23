package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.ai.ShownPosts
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.PictureNgInput
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.classic.WithheldPosts
import com.valoser.futacha.shared.classic.awaitMayLeaveTheScreen
import com.valoser.futacha.shared.classic.classicNgChain
import com.valoser.futacha.shared.classic.mayLeaveTheScreen
import com.valoser.futacha.shared.classic.toThreadPage
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.SameInstance
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Everything the shown list of a thread is worked out from. It is both the key the list is made again by and what a made
 * list is checked against, so "ready" and "made again" can never mean two things: whatever leaves the screen is read from
 * a list only while it was made from what the screen holds now.
 */
internal data class ToshiakiThreadFilterInput(
    val snapshot: SameInstance<ClassicThreadSnapshot?>,
    val tabKey: String,
    val showDeletedPosts: Boolean,
    val hideDeletedRows: Boolean,
    val tree: Boolean,
    val ngEnabled: Boolean,
    val ngChain: Boolean,
    val ngRules: List<ClassicNgRule>,
    val commonNgRules: List<ClassicNgRule>,
    val hiddenByPicture: Set<String>,
    val hiddenByAi: Set<String>,
)

/** The posts every rule but the AI's own hiding leaves, and what they were made from. */
internal class ToshiakiLeftByRules(val input: ToshiakiThreadFilterInput, val left: List<ClassicPostSnapshot>) {
    /** The posts of the thread those rules hide. */
    val hidden: Set<String> = left.mapTo(HashSet()) { it.postNo }.let { kept ->
        input.snapshot.value?.posts.orEmpty().mapNotNullTo(HashSet()) { post -> post.postNo.takeIf { it !in kept } }
    }
}

/** What hides posts of the thread shown, as the screen holds it, for everything that takes text out of it. */
internal class ToshiakiThreadHiding {
    /** What the list is to be made from now (written as the screen is drawn). */
    var filterInput by mutableStateOf<ToshiakiThreadFilterInput?>(null)
    var leftByRules by mutableStateOf<ToshiakiLeftByRules?>(null)
    var pictureInput by mutableStateOf(PictureNgInput(emptyList<Any>(), emptyList(), 0))
    var pictures by mutableStateOf<PictureVerdicts?>(null)

    /** The posts the pictures hide. The screen reads this and not [pictures]: an answer that hides nothing new draws nothing. */
    val hiddenByPicture: Set<String> by derivedStateOf { pictures?.hidden.orEmpty() }

    /** [leftByRules] when it is about the thread, the rules and the pictures judged as they are now. */
    fun leftNow(): ToshiakiLeftByRules? = leftByRules?.takeIf { it.input == filterInput && isAboutNow(it.input) }

    /** The picture rules the thread's list goes by: none while NG is off there. */
    val outgoingPictures: PictureNgInput
        get() = pictureInput.let { if (filterInput?.ngEnabled == false) PictureNgInput(it.posts, emptyList(), it.threshold) else it }

    private fun isAboutNow(input: ToshiakiThreadFilterInput): Boolean =
        outgoingPictures.rules.isEmpty() || pictures.let { it != null && it.input == pictureInput && it.hidden == input.hiddenByPicture }

    /**
     * [speech] when it was made from what the screen holds now. Not whether the pictures were judged since: with the
     * screen off the list is not made again, and the answers go on arriving ([mayBeRead] is asked for each post).
     */
    fun speechNow(speech: ToshiakiReadAloudVisibleSnapshot): ToshiakiReadAloudVisibleSnapshot? =
        speech.takeIf { it.madeFrom == filterInput }

    suspend fun awaitSpeech(speech: () -> ToshiakiReadAloudVisibleSnapshot): ToshiakiReadAloudVisibleSnapshot =
        speechNow(speech()) ?: requireNotNull(snapshotFlow { speechNow(speech()) }.first { it != null })

    /** Whether the voice may read [postNo], waiting a moment for its picture to be judged. */
    suspend fun mayBeRead(postNo: String): Boolean {
        if (!awaitMayLeaveTheScreen(postNo, { pictures }, { outgoingPictures })) return false
        val input = filterInput ?: return true
        val hiddenNow = pictures?.hidden.orEmpty()
        if (!input.ngChain || outgoingPictures.rules.isEmpty() || hiddenNow == input.hiddenByPicture) return true
        // Pictures judged after the list was made: a reply to one of their posts is hidden with it.
        return withContext(AppDispatchers.parsing) { postNo !in classicNgChain(input.snapshot.value?.posts.orEmpty(), hiddenNow) }
    }

    /** The same without waiting: false while it is not known. */
    fun mayBeReadNow(postNo: String): Boolean = pictures.mayLeaveTheScreen(postNo, outgoingPictures) == true

    val hasPictureRules: Boolean get() = outgoingPictures.rules.isNotEmpty()

    /** What the moderation is not given; null while it is worked out, or [enabled] is not set (the screen then follows nothing here). */
    @Composable
    fun rememberWithheld(enabled: Boolean): WithheldPosts? =
        if (enabled) remember(leftNow(), pictures, outgoingPictures) { withheld() } else null

    fun withheld(): WithheldPosts? = leftNow()?.let { WithheldPosts.from(it.hidden, pictures, outgoingPictures, it.input.ngChain) }
}

/**
 * Judges the thread's pictures by the look-alike rules, the persisted and remembered hashes first, and keeps the answers
 * in [hiding] as they arrive; what was found before a refresh cut it short is stored, so the next pass goes on from it.
 */
@Composable
internal fun ToshiakiThreadPicturesEffect(
    hiding: ToshiakiThreadHiding,
    input: PictureNgInput,
    posts: List<ClassicPostSnapshot>,
    httpClient: FutachaHttp?,
    store: ClassicStore?,
) {
    androidx.compose.runtime.SideEffect { hiding.pictureInput = input }
    LaunchedEffect(input, httpClient, store) {
        judgeCompatPictures(httpClient, store, posts, input.rules, input.threshold, madeFrom = input.posts) { hiding.pictures = it }
    }
}

private class ToshiakiSummaryPosts(val left: ToshiakiLeftByRules, val withheld: WithheldPosts, val posts: ShownPosts)

/** What the summary may read of the thread shown; null while a rule or a picture is still being judged (it waits then). */
@Composable
internal fun rememberToshiakiSummaryPosts(hiding: ToshiakiThreadHiding, tabKey: String, enabled: Boolean): ShownPosts? {
    if (!enabled) return null
    val left = hiding.leftNow()
    val pictures = hiding.pictures
    val now = hiding.outgoingPictures
    val withheld = remember(left, pictures, now) { left?.let { WithheldPosts.fromFinished(it.hidden, pictures, now) } }
    val made by produceState<ToshiakiSummaryPosts?>(null, left, withheld, tabKey) {
        val snapshot = left?.input?.snapshot?.value
        value = if (snapshot == null || withheld == null) null else withContext(AppDispatchers.parsing) {
            // The posts as the list has them (the text of a deleted one covered), not as they came.
            ToshiakiSummaryPosts(left, withheld, ShownPosts.of(snapshot.copy(posts = left.left).toThreadPage(tabKey).posts, withheld))
        }
    }
    return made?.takeIf { it.left === left && it.withheld == withheld }?.posts
}
