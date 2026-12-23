package com.valoser.futacha.shared.media.edit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.valoser.futacha.shared.media.video.model.MosaicMask
import kotlin.math.*

internal data class EditPoint(val x: Float, val y: Float) {
    init { require(x.isFinite() && y.isFinite()) }
    fun constrained() = EditPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
}
internal data class EditBounds(val left: Float, val top: Float, val width: Float, val height: Float) {
    init { require(listOf(left, top, width, height).all { it.isFinite() }) }
    fun constrained(): EditBounds {
        val w = width.coerceIn(.01f, 1f); val h = height.coerceIn(.01f, 1f)
        return EditBounds(left.coerceIn(0f, 1f - w), top.coerceIn(0f, 1f - h), w, h)
    }
    fun contains(p: EditPoint) = p.x in left..left + width && p.y in top..top + height
}
internal enum class EditStyle { MOSAIC, BLACK }
internal data class EditRegion(
    val id: Int,
    val bounds: EditBounds = EditBounds(.25f, .25f, .5f, .5f),
    val style: EditStyle = EditStyle.MOSAIC,
    val blockFraction: Float = .04f,
    val darkness: Float = 0f,
    val label: String? = null,
    val confidence: Float? = null,
    val contour: MosaicMask? = null,
    val contourMargin: Int = 2,
    val contourUncertain: Boolean = false
)
internal data class EditStroke(val points: List<EditPoint>, val diameter: Float, val erase: Boolean)
internal data class ImageEditDocument(
    val strokes: List<EditStroke> = emptyList(),
    val regions: List<EditRegion> = emptyList(),
    val brushBlockFraction: Float = .04f,
    val brushOpacity: Float = 1f,
    val analysed: Boolean = false,
    val reviewed: Boolean = false
) {
    val needsReview: Boolean get() = analysed && !reviewed
    /** What the picture is drawn from: an image rendered from equal [pixels] is this document's image. */
    val pixels: ImageEditPixels get() = ImageEditPixels(strokes, regions, brushBlockFraction, brushOpacity)
    val hasEmptyContour: Boolean get() = regions.any { it.contour?.isEmpty == true }
    fun requireExportReady() {
        check(!hasEmptyContour) { "空の輪郭があります。塗り足すか、枠全体に戻してから保存してください" }
        check(!needsReview) { "画像全体を確認し、「確認・修正済み」にしてから保存してください" }
    }
    /** This document with one more region of a free id; null when it is full. Taken from the document it is added to. */
    fun withNewRegion(): Pair<ImageEditDocument, Int>? {
        if (regions.size >= MAX_REGIONS) return null
        val id = (regions.maxOfOrNull { it.id } ?: 0) + 1
        return copy(regions = regions + EditRegion(id)) to id
    }
    fun validated(): ImageEditDocument = apply {
        require(strokes.size <= 128 && strokes.sumOf { it.points.size } <= MAX_POINTS) { STROKES_FULL_MESSAGE }
        require(regions.size <= MAX_REGIONS && regions.map { it.id }.distinct().size == regions.size) { "枠は16個までです" }
        require(brushBlockFraction.isFinite() && brushBlockFraction in .005f.. .2f && brushOpacity.isFinite() && brushOpacity in 0f..1f)
        strokes.forEach { s ->
            require(s.points.isNotEmpty() && s.diameter.isFinite() && s.diameter in .005f.. .3f)
            require(s.points.all { it.x in 0f..1f && it.y in 0f..1f })
        }
        regions.forEach { r ->
            require(r.contourMargin in 0..MosaicMask.MAX_MARGIN)
            require(r.bounds == r.bounds.constrained())
            require(r.blockFraction.isFinite() && r.blockFraction in .005f.. .2f && r.darkness.isFinite() && r.darkness in 0f..1f)
            require(r.confidence == null || (r.confidence.isFinite() && r.confidence in 0f..1f))
            require(r.label == null || r.label.length <= 80)
        }
    }
}

private const val MAX_REGIONS = 16
private const val MAX_POINTS = 32_768
private const val STROKES_FULL_MESSAGE = "手描きの上限です。画像を保存して編集を続けてください"

/** The fields of an [ImageEditDocument] its picture is drawn from (not the review marks). */
internal data class ImageEditPixels(
    val strokes: List<EditStroke>,
    val regions: List<EditRegion>,
    val brushBlockFraction: Float,
    val brushOpacity: Float,
)

/**
 * History contains immutable vector edits, never full bitmap copies. One drag is one undo.
 *
 * "Reviewed" is set only by [review], with the pixels of the image the person looked at: an edit never sets it, and an edit
 * that changes the picture clears it. Marking the newest edit while an older image was on screen confirmed what was not seen.
 */
/** [initial] is where the history starts: a session brought back after the process ended starts from its kept document. */
internal class ImageEditHistory(initial: ImageEditDocument = ImageEditDocument()) {
    private val current = MutableStateFlow(initial.validated())
    val document = current.asStateFlow()
    private val committedFlow = MutableStateFlow(current.value)
    /** The document after each commit, undo and redo (never a gesture still running): what a kept session writes. */
    val committedDocument = committedFlow.asStateFlow()
    val availability = MutableStateFlow(false to false)
    private fun notifyHistory() { availability.value = canUndo to canRedo }
    private var committed = current.value
    private val undo = ArrayDeque<ImageEditDocument>()
    private val redo = ArrayDeque<ImageEditDocument>()
    /**
     * One drag, from its start. An undo, a redo, a cancel or a review ends it while the finger is still down: what the
     * finger does afterwards belongs to nothing, and is dropped. (The points went on into another, finished stroke.)
     */
    class Gesture internal constructor() { internal var stroke: DrawnStroke? = null }
    internal class DrawnStroke(val points: GrowingPoints, val value: EditStroke)
    private var gesture: Gesture? = null
    fun beginGesture(): Gesture = Gesture().also { gesture = it }
    fun isOpen(asked: Gesture?): Boolean = asked != null && asked === gesture

    /** A stroke starts in [asked]; fails as an edit past the limits does. */
    fun beginStroke(asked: Gesture, point: EditPoint, diameter: Float, erase: Boolean) {
        if (!isOpen(asked)) return
        val free = MAX_POINTS - current.value.strokes.sumOf { it.points.size }
        require(free > 0) { STROKES_FULL_MESSAGE }
        val points = GrowingPoints(free)
        check(points.add(point))
        val stroke = EditStroke(points.list(), diameter, erase)
        preview { it.copy(strokes = it.strokes + stroke) }
        asked.stroke = DrawnStroke(points, stroke)
    }

    /** One more point of the stroke of [asked]; nothing when that drag is over. Its cost does not grow with the stroke. */
    fun extendStroke(asked: Gesture, point: EditPoint) {
        val drawn = asked.stroke
        val before = current.value
        if (!isOpen(asked) || drawn == null || before.strokes.lastOrNull() !== drawn.value) return
        require(point.x in 0f..1f && point.y in 0f..1f)
        require(drawn.points.add(point)) { STROKES_FULL_MESSAGE }
        val longer = drawn.value.copy(points = drawn.points.list())
        asked.stroke = DrawnStroke(drawn.points, longer)
        // Checked as it began; a point within the picture and the limit breaks no other check.
        current.value = before.copy(strokes = before.strokes.dropLast(1) + longer, reviewed = false)
    }
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    fun preview(transform: (ImageEditDocument) -> ImageEditDocument) {
        val before = current.value
        val after = transform(before).validated()
        // All edits, including hand strokes, are vectors in this history. Undo can therefore
        // restore approval only together with the exact image that was approved.
        val pixelsChanged = before.pixels != after.pixels
        current.value = if (pixelsChanged || (after.reviewed && !before.reviewed)) after.copy(reviewed = false) else after
    }
    /**
     * Marks the analysed document reviewed when [shown] (the pixels of the image on screen) are its pixels; false, changing
     * nothing, when the picture changed since that image was drawn or nothing was analysed.
     */
    fun review(shown: ImageEditPixels): Boolean {
        cancelGesture()
        val now = current.value
        if (!now.analysed || now.pixels != shown) return false
        current.value = now.copy(reviewed = true)
        commit()
        return true
    }
    fun commit() {
        if (current.value == committed) return
        undo.addLast(committed)
        if (undo.size > 50) undo.removeFirst()
        // A finished stroke holds its own points, and no longer the storage it grew in.
        gesture?.stroke?.let { drawn ->
            val finished = drawn.value.copy(points = drawn.value.points.toList())
            current.value = current.value.let { now -> now.copy(strokes = now.strokes.map { if (it === drawn.value) finished else it }) }
            gesture?.stroke = DrawnStroke(drawn.points, finished)
        }
        committed = current.value; redo.clear(); notifyHistory(); committedFlow.value = committed
    }
    fun change(transform: (ImageEditDocument) -> ImageEditDocument) { preview(transform); commit() }
    /**
     * Adds a region and answers its id; null when the document is full. The id comes from the newest document, not from
     * the one a screen drew: two presses before the next frame made two regions of one id, which no document may hold.
     */
    fun addRegion(): Int? {
        var added: Int? = null
        change { document -> document.withNewRegion()?.let { (next, id) -> added = id; next } ?: document }
        return added
    }
    fun cancelGesture() { gesture = null; current.value = committed }
    fun undo() { cancelGesture(); if (undo.isNotEmpty()) { redo.addLast(committed); committed = undo.removeLast(); current.value = committed; notifyHistory(); committedFlow.value = committed } }
    fun redo() { cancelGesture(); if (redo.isNotEmpty()) { undo.addLast(committed); committed = redo.removeLast(); current.value = committed; notifyHistory(); committedFlow.value = committed } }
}

internal data class EditorViewport(val left: Float, val top: Float, val width: Float, val height: Float) {
    fun point(x: Float, y: Float, clamp: Boolean = false): EditPoint? {
        if (width <= 0 || height <= 0 || !x.isFinite() || !y.isFinite()) return null
        val p = EditPoint((x - left) / width, (y - top) / height)
        return if (clamp) p.constrained() else p.takeIf { it.x in 0f..1f && it.y in 0f..1f }
    }
    companion object {
        fun fit(imageWidth: Int, imageHeight: Int, canvasWidth: Int, canvasHeight: Int): EditorViewport {
            require(imageWidth > 0 && imageHeight > 0)
            val scale = min(canvasWidth.toFloat() / imageWidth, canvasHeight.toFloat() / imageHeight).coerceAtLeast(0f)
            val w = imageWidth * scale; val h = imageHeight * scale
            return EditorViewport((canvasWidth - w) / 2, (canvasHeight - h) / 2, w, h)
        }
    }
}
