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
 * One slot, owned by the form that picked them ([set]'s owner, see `rememberAimogeExtrasOwner`). They go only with the
 * first picture they were picked with while that form still shows it (audit PST-01): the form reports what it shows
 * ([follow]); removing that picture or putting another one in its place forgets them, so no picture the form no
 * longer shows is sent with a post.
 *
 * Final audit F-1/Z-1/Z-2: the post takes them when it is sent ([captureForPost], passed to the repository with
 * [withAimogeExtras]), not when the repository gets to them (futacha closed its form first and lost them). A form
 * that leaves the screen ([park]) keeps them aside under its own keys (its thread); the same form back with the same
 * first picture (a failed post reopened, the post screen left and opened again) takes them again, any other form
 * forgets them as soon as it shows another picture, and a parked hold is never sent.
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
    private val held = MutableStateFlow<Held?>(null)

    /** F-5: the forms still preparing (removing the location of) their 2nd and 3rd pictures, with the board's slug. */
    private val preparing = MutableStateFlow<Map<Any, Pair<String, Int>>>(emptyMap())

    /** Changes whenever the slot does (a form then looks at its attachment again). */
    val changes: StateFlow<Any?> get() = held

    private fun slugOf(boardUrl: String): String? =
        com.valoser.futacha.shared.site.canonicalizeSiteBoardUrl(boardUrl)
            ?.takeIf { it.site == com.valoser.futacha.shared.site.BoardSite.AIMOGE }?.boardPath

    /** Holds [pictures] for [owner]'s form; [first] is the first picture they go with. */
    fun set(boardUrl: String, pictures: List<SanitizedAttachment>, owner: Any? = null, first: ImageData? = null) {
        val slug = slugOf(boardUrl)
        held.value = if (slug == null || pictures.isEmpty()) null else Held(slug, pictures, owner, first, shown = null)
    }

    /** What is held for this board (the screen's own counting); with [owner], only what that form holds. */
    fun of(boardUrl: String, owner: Any? = null): List<SanitizedAttachment> =
        held.value?.takeIf { it.slug == slugOf(boardUrl) && it.parkedKeys == null && (owner == null || it.owner === owner) }
            ?.pictures.orEmpty()

    /**
     * What may go with a post on this board now: a form's pictures only while it shows their first one. Phase 14 7-6
     * (12-C2): the repository no longer reads this; a post sends only what [captureForPost] fixed.
     */
    fun forPost(boardUrl: String): List<SanitizedAttachment> =
        held.value?.takeIf { it.slug == slugOf(boardUrl) && it.sendable() }?.pictures.orEmpty()

    private fun Held.sendable() = parkedKeys == null && (owner == null || shown != null)

    /**
     * F-1: what goes with the post being sent now, taken when it is sent (the form's submit, while the form is still
     * on screen) and handed to the repository with [withAimogeExtras]. F-5: a form still preparing its pictures is
     * waited for there.
     */
    fun captureForPost(boardUrl: String): AimogeExtrasCapture {
        val slug = slugOf(boardUrl) ?: return AimogeExtrasCapture.NONE
        val now = held.value?.takeIf { it.slug == slug && it.sendable() }
        val waiting = preparing.value.filterValues { it.first == slug }.keys
        return AimogeExtrasCapture(slug, now?.pictures.orEmpty(), waiting, now?.owner)
    }

    internal suspend fun picturesOf(capture: AimogeExtrasCapture): List<SanitizedAttachment> {
        if (capture.waitingFor.isEmpty()) return capture.pictures
        withTimeoutOrNull(PREPARE_WAIT_MILLIS) { preparing.first { map -> capture.waitingFor.none { it in map } } }
        val now = held.value
        val ofWaitedForm = now != null && now.slug == capture.slug &&
            (capture.waitingFor.any { it === now.owner } || capture.waitingFor.any { it === now.formerOwner })
        if (ofWaitedForm) return now.pictures
        // Gemini 12-07 r2 R2-H2: pictures taken while their own form was still removing their place may still hold
        // it; when that form's hold is gone (every one failed, or the form closed mid-way), none of them goes.
        val capturedWhilePrepared = capture.owner != null && capture.waitingFor.any { it === capture.owner }
        return if (capturedWhilePrepared) emptyList() else capture.pictures
    }

    /** F-5: [owner]'s form is preparing pictures for [boardUrl] until [endPreparing]. */
    fun beginPreparing(owner: Any, boardUrl: String) {
        val slug = slugOf(boardUrl) ?: return
        preparing.update { map -> map + (owner to (slug to ((map[owner]?.second ?: 0) + 1))) }
    }

    fun endPreparing(owner: Any) {
        preparing.update { map ->
            val (slug, count) = map[owner] ?: return@update map
            if (count <= 1) map - owner else map + (owner to (slug to count - 1))
        }
    }

    /**
     * [owner]'s form now shows [attachment]. The held pictures stay only with the first picture they were picked with
     * (or the form's own copy of it: compressed, converted or with its location removed, which keeps the name's stem).
     * A parked hold is taken again by a form with the same [keys] that shows the very picture it parked with (with
     * [matchContent], also a copy with the same bytes: a draft read back from a file); another picture forgets it.
     */
    fun follow(owner: Any, attachment: SanitizedAttachment?, keys: List<Any?> = emptyList(), matchContent: Boolean = false) {
        val now = held.value ?: return
        val parkedKeys = now.parkedKeys
        if (parkedKeys != null) {
            if (parkedKeys != keys) return
            val first = now.first
            when {
                attachment == null -> Unit // the draft's picture is still on its way back
                first != null && (attachment.image === first || (matchContent && attachment.fileName.isNotEmpty() &&
                    !attachment.isHandwriting && attachment.bytes.contentEquals(first.bytes))) ->
                    held.compareAndSet(now, Held(now.slug, now.pictures, owner, first, attachment))
                else -> forget(now)
            }
            return
        }
        if (now.owner !== owner) return
        val shown = now.shown
        when {
            shown != null && attachment !== shown && now.acceptCopyOfShown && attachment != null && isCopyOf(attachment.image, shown.image) ->
                held.compareAndSet(now, now.claimedBy(attachment))
            shown != null -> if (attachment !== shown) forget(now)
            attachment == null -> Unit // the first picture is still on its way (compression, a question)
            attachment.image === now.first || isCopyOf(attachment.image, now.first) -> held.compareAndSet(now, now.claimedBy(attachment))
            else -> forget(now)
        }
    }

    private fun isCopyOf(attachment: ImageData, first: ImageData?): Boolean {
        if (first == null || attachment.isHandwriting || first.isHandwriting) return false
        fun stem(name: String) = name.substringBeforeLast('.', name)
        return stem(attachment.fileName) == stem(first.fileName)
    }

    private fun forget(expected: Held) { held.compareAndSet(expected, null) }

    /**
     * Gemini 12-07 r2 R2-H1: the form showing [shown] replaces it by its copy without the place (a draft reopened with
     * the box on); the held pictures stay with that copy instead of being forgotten as "another picture".
     */
    fun keepWithCopyOf(shown: SanitizedAttachment) {
        held.update { now -> if (now != null && now.parkedKeys == null && now.shown === shown) now.with(acceptCopyOfShown = true) else now }
    }

    /** [owner]'s form closed or moved to another thread: its pictures are forgotten. */
    fun clearOwnedBy(owner: Any) {
        val now = held.value ?: return
        if (now.owner === owner) forget(now)
    }

    /**
     * Z-1/Z-2/F-1: [owner]'s form left the screen. Its pictures are kept aside under [keys] (never sent while parked);
     * the same form back with the same first picture takes them again ([follow]).
     */
    fun park(owner: Any, keys: List<Any?>) {
        val now = held.value ?: return
        if (now.owner !== owner) return
        val first = now.shown?.image ?: now.first
        if (first == null) forget(now)
        else held.compareAndSet(now, Held(now.slug, now.pictures, owner = null, first = first, shown = null, parkedKeys = keys, formerOwner = owner))
    }

    /**
     * C-4: a post that took [pictures] ([forPost]) went out: forgets them only if the slot still holds that very list.
     * A form that picked anew while the post was on its way (a second reply form in the same thread) keeps its pictures.
     */
    fun clearIfStill(pictures: List<SanitizedAttachment>) {
        val now = held.value ?: return
        if (now.pictures === pictures) forget(now)
    }

    fun clear() { held.value = null }
    fun clearAll() {
        clear()
        preparing.value = emptyMap()
    }

    private const val PREPARE_WAIT_MILLIS = 60_000L
}

/** F-1: the あいもげ pictures a post took when it was sent ([AimogePendingExtras.captureForPost]). */
class AimogeExtrasCapture internal constructor(
    internal val slug: String?,
    internal val pictures: List<SanitizedAttachment>,
    internal val waitingFor: Set<Any>,
    /** The form whose pictures [pictures] are. */
    internal val owner: Any? = null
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

/** The 2nd and 3rd pictures: あいもげ takes 3 in one post. */
const val AIMOGE_EXTRA_PICTURES_MAX = 2
