package com.valoser.futacha.shared.classic

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What picture NG says of one post or picture. "Not looked at yet" is an answer of its own, never "allowed". */
enum class PictureVerdict { NOT_DECIDED, MAY_BE_SHOWN, HIDDEN }

/**
 * What a judgement of a list's pictures was made from. Two are equal only for the same list itself (not an equal one: a
 * page fetched again is judged again) under the same rules and threshold.
 */
class PictureNgInput(val posts: List<*>, val rules: List<ClassicNgRule>, val threshold: Int) {
    override fun equals(other: Any?): Boolean = other is PictureNgInput &&
        posts === other.posts && threshold == other.threshold && rules == other.rules
    override fun hashCode(): Int = 31 * System.identityHashCode(posts) + threshold
}

/**
 * The answers so far for every post (or picture) of [input], by its id.
 *
 * On screen a picture not decided yet is shown as before ([hidden] is what goes away). Whatever leaves the screen (the
 * reading voice, an AI) goes by [WithheldPosts] or [awaitMayLeaveTheScreen]: neither what is hidden nor what is not
 * decided goes out, and answers made for another list or other rules decide nothing.
 */
class PictureVerdicts(
    val input: PictureNgInput,
    val hidden: Set<String>,
    /** Not looked at yet, or its picture could not be read ([ended] tells: nothing more comes for this input). */
    val undecided: Set<String>,
    /** Every picture was tried: what is still in [undecided] stays so. */
    val ended: Boolean,
) {
    operator fun get(id: String): PictureVerdict = when (id) {
        in hidden -> PictureVerdict.HIDDEN
        in undecided -> PictureVerdict.NOT_DECIDED
        else -> PictureVerdict.MAY_BE_SHOWN
    }

    /** Hidden, or not known to be allowed. */
    val withheld: Set<String> = if (undecided.isEmpty()) hidden else if (hidden.isEmpty()) undecided else hidden + undecided

    companion object {
        /** No picture rule applies: every picture may be shown. */
        fun allShown(input: PictureNgInput): PictureVerdicts = PictureVerdicts(input, emptySet(), emptySet(), ended = true)
    }
}

/** Whether [id] may leave the screen for [now]; null while that is still being found out. A picture nobody could read keeps its post in. */
fun PictureVerdicts?.mayLeaveTheScreen(id: String, now: PictureNgInput): Boolean? = when {
    now.rules.isEmpty() -> true
    this == null || input != now -> null
    else -> when (this[id]) {
        PictureVerdict.HIDDEN -> false
        PictureVerdict.MAY_BE_SHOWN -> true
        PictureVerdict.NOT_DECIDED -> if (ended) false else null
    }
}

/**
 * The same, waiting for the answer at most [PICTURE_VERDICT_WAIT_MILLIS] (the reading voice asks post by post, right
 * before each is spoken). A post still not decided then is left out. [verdicts] and [now] are read from screen state.
 */
suspend fun awaitMayLeaveTheScreen(id: String, verdicts: () -> PictureVerdicts?, now: () -> PictureNgInput): Boolean =
    awaitMayLeaveTheScreen { verdicts().mayLeaveTheScreen(id, now()) }

/** The same for an answer made of more than the pictures; [answer] is null while it is not known, and reads screen state. */
suspend fun awaitMayLeaveTheScreen(answer: () -> Boolean?): Boolean =
    answer() ?: withTimeoutOrNull(PICTURE_VERDICT_WAIT_MILLIS) { snapshotFlow(answer).first { it != null } } ?: false

/** Several of a pass's requests at their limit, one after another. */
const val PICTURE_VERDICT_WAIT_MILLIS = 10_000L

/**
 * The posts that may not go out of the app: what the screen hides, and what picture NG has not decided. Made only by
 * [from], which cannot be asked without the answers of picture NG; there is none (null) while these are not about the
 * posts and rules asked for, and nothing goes out then.
 */
class WithheldPosts private constructor(val ids: Set<String>) {
    operator fun contains(id: String): Boolean = id in ids
    override fun equals(other: Any?): Boolean = other is WithheldPosts && ids == other.ids
    override fun hashCode(): Int = ids.hashCode()

    companion object {
        /**
         * [hidden] is what the screen hides for the same posts, by every rule there is. With [chain] (whoever replies to a
         * hidden post is hidden too) any post may still turn out hidden while a picture is not decided: none until then.
         */
        fun from(hidden: Set<String>, pictures: PictureVerdicts?, now: PictureNgInput, chain: Boolean): WithheldPosts? = when {
            now.rules.isEmpty() -> WithheldPosts(hidden)
            pictures == null || pictures.input != now -> null
            chain && !pictures.ended -> null
            else -> WithheldPosts(hidden + pictures.withheld)
        }

        /** [from] once every picture was tried: for what is made once from the whole list, as a summary. */
        fun fromFinished(hidden: Set<String>, pictures: PictureVerdicts?, now: PictureNgInput): WithheldPosts? =
            if (now.rules.isNotEmpty() && pictures?.ended != true) null else from(hidden, pictures, now, chain = false)
    }
}

/** What a thread keeps from its two AI passes: the moderation goes on as the pictures are judged, the summary waits for all. */
data class WithheldFromAi(val moderation: WithheldPosts?, val summary: WithheldPosts?) {
    companion object {
        /** [hidden] is null while the rules have not looked at the posts and rules of now: nothing is read then. */
        fun of(hidden: Set<String>?, pictures: PictureVerdicts?, now: PictureNgInput, chain: Boolean): WithheldFromAi = WithheldFromAi(
            hidden?.let { WithheldPosts.from(it, pictures, now, chain) },
            hidden?.let { WithheldPosts.fromFinished(it, pictures, now) }
        )
    }
}
