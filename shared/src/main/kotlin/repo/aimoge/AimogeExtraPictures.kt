package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The 2nd and 3rd pictures of one あいもげ post, carried beside a [com.valoser.futacha.shared.repo.BoardRepository]
 * reply/new thread (whose signature holds one picture) so every Futaba path stays as it is. Only the あいもげ
 * repository reads it; a post screen sets it only for an あいもげ board.
 */
class AimogeExtraPictures(val pictures: List<SanitizedAttachment>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AimogeExtraPictures>
    override fun toString(): String = "AimogeExtraPictures(${pictures.size})"
}

/**
 * The 2nd and 3rd pictures a post screen chose for an あいもげ post. The post screens of the four modes hand only one
 * picture to the repository (and may still shrink it), so the rest wait here for the board they were picked on; the
 * あいもげ repository takes them with the post's first picture and forgets them once the post went out.
 *
 * Each form has its own, owned by the form that picked them ([set]'s owner, see `rememberAimogeExtrasOwner`): with one slot
 * for the app, a pick in one thread's form forgot the pictures put aside by another's. They go only with the
 * first picture they were picked with while that form still shows it (audit PST-01): the form reports what it shows
 * ([follow]); removing that picture or putting another one in its place forgets them, so no picture the form no
 * longer shows is sent with a post.
 *
 * Final audit F-1/Z-1/Z-2: the post takes them when it is sent ([captureForPost], passed to the repository with
 * [withAimogeExtras]), not when the repository gets to them (futacha closed its form first and lost them). A form
 * that leaves the screen ([park]) keeps them aside under its own keys (its thread); the same form back with the same
 * first picture (a failed post reopened, the post screen left and opened again) takes them again, that form showing
 * another picture forgets them, and a parked hold is never sent. What is put aside is bounded ([PARKED_MAX_BYTES],
 * [PARKED_MAX_FORMS]): the longest put aside goes first, and its form is told when it comes back ([takeLost]).
 */
object AimogePendingExtras {
    private class Held(
        val slug: String,
        val pictures: List<SanitizedAttachment>,
        val owner: Any?,
        /** The picture the pick made (or found as) the first one; the form may still be compressing it. */
        val first: ImageData?,
        /** The first picture as the form shows it; null until the form shows it. */
        val shown: SanitizedAttachment?,
        /** Set while the form is off screen: the keys of the form that may take them again. */
        val parkedKeys: List<Any?>? = null,
        /** The form that parked them (a post captured while it was still picking). */
        val formerOwner: Any? = null,
        /** Gemini 12-07 M-07: the form is replacing [shown] by its processed copy; that copy keeps them. */
        val acceptCopyOfShown: Boolean = false
    ) {
        fun claimedBy(picture: SanitizedAttachment) = Held(slug, pictures, owner, first, picture)
        fun with(pictures: List<SanitizedAttachment> = this.pictures, acceptCopyOfShown: Boolean = this.acceptCopyOfShown) =
            Held(slug, pictures, owner, first, shown, parkedKeys, formerOwner, acceptCopyOfShown)
    }

    /** Every form's pictures, the longest held first, and the forms (by their keys) whose pictures were let go for room. */
    private data class Holds(val holds: List<Held> = emptyList(), val lost: List<List<Any?>> = emptyList()) {
        fun replacing(old: Held, new: Held?): Holds {
            val at = holds.indexOfFirst { it === old }
            if (at < 0) return this // changed meanwhile: the newer one stays
            return copy(holds = if (new == null) holds - old else holds.toMutableList().apply { set(at, new) })
        }
    }
    private val held = MutableStateFlow(Holds())

    private fun change(old: Held, new: Held?) = held.update { it.replacing(old, new) }

    /** A form preparing (removing the location of) its 2nd and 3rd pictures: the board's slug, how many picks, their first. */
    private class Preparing(val slug: String, val count: Int, val first: ImageData)

    /** F-5: the forms still preparing their 2nd and 3rd pictures. */
    private val preparing = MutableStateFlow<Map<Any, Preparing>>(emptyMap())

    /** Changes whenever what is held does (a form then looks at its attachment again). */
    val changes: StateFlow<Any?> get() = held

    private fun slugOf(boardUrl: String): String? =
        com.valoser.futacha.shared.site.canonicalizeSiteBoardUrl(boardUrl)
            ?.takeIf { it.site == com.valoser.futacha.shared.site.BoardSite.AIMOGE }?.boardPath

    /** Holds [pictures] for [owner]'s form; [first] is the first picture they go with. */
    fun set(boardUrl: String, pictures: List<SanitizedAttachment>, owner: Any? = null, first: ImageData? = null) {
        val slug = slugOf(boardUrl)
        val new = if (slug == null || pictures.isEmpty()) null else Held(slug, pictures, owner, first, shown = null)
        held.update { now -> now.copy(holds = now.holds.filterNot { it.parkedKeys == null && it.owner === owner } + listOfNotNull(new)) }
    }

    /** What is held for this board; with [owner], only what that form holds. */
    fun of(boardUrl: String, owner: Any? = null): List<SanitizedAttachment> {
        val slug = slugOf(boardUrl)
        return held.value.holds.lastOrNull { it.slug == slug && it.parkedKeys == null && (owner == null || it.owner === owner) }?.pictures.orEmpty()
    }

    /**
     * What [owner]'s form holds now (or put aside as it left the screen), and their first picture as it shows it (null
     * until it does); null when it holds none.
     */
    internal class HeldNow(val pictures: List<SanitizedAttachment>, val first: ImageData?)

    internal fun heldWithItsFirst(owner: Any): HeldNow? =
        held.value.holds.lastOrNull { if (it.parkedKeys == null) it.owner === owner else it.formerOwner === owner }
            ?.let { HeldNow(it.pictures, it.shown?.image ?: it.first.takeIf { _ -> it.parkedKeys != null }) }

    /**
     * [pictures] kept before the app ended ([AimogeKeptExtras]) go with [shown] again, on [owner]'s form. False when the
     * form holds others by now (a pick made meanwhile is newer).
     */
    internal fun bringBack(boardUrl: String, owner: Any, pictures: List<SanitizedAttachment>, shown: SanitizedAttachment): Boolean {
        val new = Held(slugOf(boardUrl) ?: return false, pictures, owner, first = shown.image, shown = shown)
        held.update { now -> if (now.holds.any { it.parkedKeys == null && it.owner === owner }) now else now.copy(holds = now.holds + new) }
        return held.value.holds.any { it === new }
    }

    /**
     * What may go with a post on this board now: a form's pictures only while it shows their first one. Phase 14 7-6
     * (12-C2): the repository no longer reads this; a post sends only what [captureForPost] fixed.
     */
    fun forPost(boardUrl: String): List<SanitizedAttachment> =
        held.value.holds.lastOrNull { it.slug == slugOf(boardUrl) && it.sendable() }?.pictures.orEmpty()

    private fun Held.sendable() = parkedKeys == null && (owner == null || shown != null)

    /**
     * F-1: what goes with the post being sent now, taken when it is sent (the form's submit, while the form is still
     * on screen) and handed to the repository with [withAimogeExtras]: only the pictures held with [first], the first
     * picture this post sends (the form showing it, or a copy made from it). F-5: a form preparing pictures for that
     * same first is waited for there, and no other form on the board. Before, the capture took and waited for the
     * board's pictures whatever their first was.
     */
    fun captureForPost(boardUrl: String, first: SanitizedAttachment?): AimogeExtrasCapture {
        val slug = slugOf(boardUrl) ?: return AimogeExtrasCapture.NONE
        if (first == null) return AimogeExtrasCapture(slug, emptyList(), emptySet())
        val going = held.value.holds.filter { it.slug == slug && it.parkedKeys == null && it.goesWith(first) }
        val now = going.lastOrNull { it.shown === first } ?: going.lastOrNull()
        val waiting = preparing.value.filterValues { it.slug == slug && isMadeFrom(first.image, it.first) }.keys
        return AimogeExtrasCapture(slug, now?.pictures.orEmpty(), waiting, now?.owner, first)
    }

    /**
     * Whether these pictures go with [sent]: the form shows it, or (no form: a test's or an old caller's) none is named. A
     * pick just made is not reported as shown until the next frame ([follow]); a post pressed in between still takes them
     * when what it sends is their first picture.
     */
    private fun Held.goesWith(sent: SanitizedAttachment): Boolean {
        if (owner == null) return true
        val shown = shown ?: return first != null && isMadeFrom(sent.image, first)
        return shown === sent || samePicture(shown.image, sent.image)
    }

    /**
     * The pictures to send with [capture]: those it took, or once the forms it waits for are done, theirs while they still
     * go with its first picture. A wait past [PREPARE_WAIT_MILLIS] refuses the post ([AimogeExtrasNotReady]): it does not
     * go out with fewer pictures than the person chose.
     */
    internal suspend fun picturesOf(capture: AimogeExtrasCapture): List<SanitizedAttachment> {
        if (capture.waitingFor.isEmpty()) return capture.pictures
        withTimeoutOrNull(PREPARE_WAIT_MILLIS) { preparing.first { map -> capture.waitingFor.none { it in map } } }
            ?: throw AimogeExtrasNotReady()
        val first = capture.first
        val ofWaitedForm = if (first == null) null else held.value.holds.lastOrNull { now ->
            now.slug == capture.slug &&
                capture.waitingFor.any { it === now.owner || it === now.formerOwner } &&
                (now.shown === first || now.shown?.let { samePicture(it.image, first.image) } == true ||
                    now.first?.let { isMadeFrom(first.image, it) } == true)
        }
        if (ofWaitedForm != null) return ofWaitedForm.pictures
        // Gemini 12-07 r2 R2-H2: pictures taken while their own form was still removing their place may still hold
        // it; when that form's hold is gone (every one failed, or the form closed mid-way), none of them goes.
        val capturedWhilePrepared = capture.owner != null && capture.waitingFor.any { it === capture.owner }
        return if (capturedWhilePrepared) emptyList() else capture.pictures
    }

    /** F-5: [owner]'s form is preparing pictures for [boardUrl] until [endPreparing]. */
    fun beginPreparing(owner: Any, boardUrl: String, first: ImageData) {
        val slug = slugOf(boardUrl) ?: return
        preparing.update { map -> map + (owner to Preparing(slug, (map[owner]?.count ?: 0) + 1, first)) }
    }

    fun endPreparing(owner: Any) {
        preparing.update { map ->
            val now = map[owner] ?: return@update map
            if (now.count <= 1) map - owner else map + (owner to Preparing(now.slug, now.count - 1, now.first))
        }
    }

    /**
     * [owner]'s form now shows [attachment]. The held pictures stay only with the first picture they were picked with
     * (or the form's own copy of it: compressed, converted or with its location removed, which keeps the name's stem).
     * A parked hold is taken again by a form with the same [keys] that shows the very picture it parked with (with
     * [matchContent], also a copy with the same bytes: a draft read back from a file); another picture forgets it.
     */
    fun follow(owner: Any, attachment: SanitizedAttachment?, keys: List<Any?> = emptyList(), matchContent: Boolean = false) {
        val all = held.value.holds
        all.filter { it.parkedKeys == keys }.forEach { followParked(it, owner, attachment, matchContent) }
        all.filter { it.parkedKeys == null && it.owner === owner }.forEach { followOwn(it, attachment) }
    }

    private fun followParked(now: Held, owner: Any, attachment: SanitizedAttachment?, matchContent: Boolean) {
        val first = now.first
        when {
            attachment == null -> Unit // the draft's picture is still on its way back
            first != null && (attachment.image === first || (matchContent && attachment.fileName.isNotEmpty() &&
                !attachment.isHandwriting && attachment.bytes.contentEquals(first.bytes))) ->
                change(now, Held(now.slug, now.pictures, owner, first, attachment))
            else -> forget(now)
        }
    }

    private fun followOwn(now: Held, attachment: SanitizedAttachment?) {
        val shown = now.shown
        when {
            shown != null && attachment !== shown && now.acceptCopyOfShown && attachment != null && isCopyOf(attachment.image, shown.image) ->
                change(now, now.claimedBy(attachment))
            shown != null -> if (attachment !== shown) forget(now)
            attachment == null -> Unit // the first picture is still on its way (compression, a question)
            attachment.image === now.first || isCopyOf(attachment.image, now.first) -> change(now, now.claimedBy(attachment))
            else -> forget(now)
        }
    }

    /**
     * Whether [attachment] is [first] or a copy made from it (stripped, compressed, converted: [com.valoser.futacha.shared.util.originOfPicture]).
     * Before, a picture whose name had the same stem counted as a copy: another picture of the same name (two pickers
     * name theirs alike) took the pictures picked with the first.
     */
    private fun isCopyOf(attachment: ImageData, first: ImageData?): Boolean =
        first != null && isMadeFrom(attachment, first)

    private fun isMadeFrom(picture: ImageData, first: ImageData): Boolean =
        picture === first || com.valoser.futacha.shared.util.originOfPicture(picture) === com.valoser.futacha.shared.util.originOfPicture(first)

    /** The same picture by what it is: its bytes, name and handwriting flag. */
    private fun samePicture(a: ImageData, b: ImageData): Boolean =
        a === b || (a.fileName == b.fileName && a.isHandwriting == b.isHandwriting && a.bytes.contentEquals(b.bytes))

    private fun forget(expected: Held) = change(expected, null)

    /**
     * Gemini 12-07 r2 R2-H1: the form showing [shown] replaces it by its copy without the place (a draft reopened with
     * the box on); the held pictures stay with that copy instead of being forgotten as "another picture".
     */
    fun keepWithCopyOf(shown: SanitizedAttachment) {
        held.update { now ->
            now.copy(holds = now.holds.map { if (it.parkedKeys == null && it.shown === shown) it.with(acceptCopyOfShown = true) else it })
        }
    }

    /**
     * Z-1/Z-2/F-1: [owner]'s form left the screen. Its pictures are kept aside under [keys] (never sent while parked);
     * the same form back with the same first picture takes them again ([follow]).
     */
    fun park(owner: Any, keys: List<Any?>) {
        held.update { now ->
            val own = now.holds.filter { it.parkedKeys == null && it.owner === owner }
            if (own.isEmpty()) return@update now
            val aside = own.mapNotNull { hold ->
                val first = hold.shown?.image ?: hold.first ?: return@mapNotNull null
                Held(hold.slug, hold.pictures, owner = null, first = first, shown = null, parkedKeys = keys, formerOwner = owner)
            }
            // The same form put aside before: what it has now takes that place.
            val before = now.holds.filterNot { it in own || (aside.isNotEmpty() && it.parkedKeys == keys) }
            now.copy(holds = before + aside).withinBounds()
        }
    }

    /** Lets the longest put aside go until the rest fits; pictures of a form on screen are never let go. */
    private fun Holds.withinBounds(): Holds {
        var now = this
        while (true) {
            val aside = now.holds.filter { it.parkedKeys != null }
            if (aside.size <= PARKED_MAX_FORMS && aside.sumOf { it.bytes() } <= PARKED_MAX_BYTES) return now
            val oldest = aside.first()
            val keysOfOldest = checkNotNull(oldest.parkedKeys)
            now = Holds(now.holds - oldest, (now.lost.filterNot { it == keysOfOldest } + listOf(keysOfOldest)).takeLast(LOST_FORMS_REMEMBERED))
        }
    }

    private fun Held.bytes(): Long = pictures.sumOf { it.bytes.size.toLong() } + (first?.bytes?.size ?: 0)

    /** Whether the pictures the form of [keys] had put aside were let go for room; told once. */
    fun takeLost(keys: List<Any?>): Boolean {
        val was = held.value.lost
        if (keys !in was) return false
        held.update { now -> now.copy(lost = now.lost.filterNot { it == keys }) }
        return true
    }

    /**
     * C-4: a post that took [pictures] ([forPost]) went out: forgets them only while that very list is held.
     * A form that picked anew while the post was on its way (a second reply form in the same thread) keeps its pictures.
     * What was kept of them on the disk goes with them, also when their form closed as it sent.
     */
    suspend fun clearIfStill(pictures: List<SanitizedAttachment>) {
        held.update { now -> now.copy(holds = now.holds.filterNot { it.pictures === pictures }) }
        // The post went out: a cancel of its caller does not leave its pictures kept.
        withContext(kotlinx.coroutines.NonCancellable) { AimogeKeptExtras.sentEverywhere(pictures) }
    }

    /**
     * Forgets the pictures [owner]'s form holds, and only those: a form that took a picture with no あいもげ pictures
     * beside it used to forget whatever was held, another form's pictures too.
     */
    fun clearFor(owner: Any?) {
        held.update { now -> now.copy(holds = now.holds.filterNot { it.parkedKeys == null && it.owner === owner }) }
    }

    /** A test's start: nothing is held or prepared. */
    @androidx.annotation.VisibleForTesting
    fun clearAll() {
        held.value = Holds()
        preparing.value = emptyMap()
    }

    private const val PREPARE_WAIT_MILLIS = 60_000L

    /** The most kept aside for forms off screen: about three posts of the largest pictures, first ones counted. */
    internal const val PARKED_MAX_BYTES = 48L * 1024 * 1024
    internal const val PARKED_MAX_FORMS = 8
    private const val LOST_FORMS_REMEMBERED = 32
}

/** F-1: the あいもげ pictures a post took when it was sent ([AimogePendingExtras.captureForPost]). */
class AimogeExtrasCapture internal constructor(
    internal val slug: String?,
    internal val pictures: List<SanitizedAttachment>,
    internal val waitingFor: Set<Any>,
    /** The form whose pictures [pictures] are. */
    internal val owner: Any? = null,
    /** The first picture the post sends; the pictures waited for must go with it. */
    internal val first: SanitizedAttachment? = null
) {
    companion object {
        /** Not an あいもげ board: nothing to pass. */
        val NONE = AimogeExtrasCapture(null, emptyList(), emptySet())
    }
}

/**
 * Runs the post [block] with the pictures [capture] took beside it ([AimogeExtraPictures]), so the あいもげ repository
 * sends exactly those (none when the capture had none) whatever happened to the form meanwhile.
 */
suspend fun <T> withAimogeExtras(capture: AimogeExtrasCapture, block: suspend () -> T): T {
    if (capture.slug == null) return block()
    val pictures = AimogePendingExtras.picturesOf(capture)
    return withContext(AimogeExtraPictures(pictures)) { block() }
}

/** The post was refused: the 2nd and 3rd pictures were still being prepared after the wait. */
class AimogeExtrasNotReady : IllegalStateException(
    "2枚目からの画像の準備が終わらなかったため、送りませんでした。少し待ってからもう一度送ってください"
)

/** The 2nd and 3rd pictures: あいもげ takes 3 in one post. */
const val AIMOGE_EXTRA_PICTURES_MAX = 2

/** Told in a form that comes back after its 2nd and 3rd pictures were let go for room. */
internal const val AIMOGE_EXTRAS_LOST_NOTICE = "2枚目からの画像は、保持できる量を超えたため外れました。もう一度選んでください"
