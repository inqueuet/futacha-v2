package com.valoser.futacha.shared.ui.media

import androidx.compose.ui.semantics.CustomAccessibilityAction
import com.valoser.futacha.shared.media.edit.EditBounds
import com.valoser.futacha.shared.media.edit.ImageEditDocument
import com.valoser.futacha.shared.media.video.model.MosaicDocument
import com.valoser.futacha.shared.media.video.model.MosaicBounds

/**
 * The editors' canvases are drawn on by touch; a screen reader or a switch reaches a region through these steps instead,
 * given as the canvas's custom actions: choose the next region, then move it or change its size a step at a time.
 * Before, choosing (in the image editor), moving and sizing a region could be done only by touch.
 * Painting a contour free hand has no step of its own: the whole box hides what it covers, and a contour is reset
 * to the box by a button.
 */
internal enum class RegionStep(val label: String, val dx: Float, val dy: Float, val grow: Float) {
    Up("選んだ範囲を上へ動かす", 0f, -REGION_STEP, 0f),
    Down("選んだ範囲を下へ動かす", 0f, REGION_STEP, 0f),
    Left("選んだ範囲を左へ動かす", -REGION_STEP, 0f, 0f),
    Right("選んだ範囲を右へ動かす", REGION_STEP, 0f, 0f),
    Larger("選んだ範囲を大きくする", 0f, 0f, REGION_STEP),
    Smaller("選んだ範囲を小さくする", 0f, 0f, -REGION_STEP),
}

private const val REGION_STEP = .05f

/** The video's box after [step], kept inside the picture. */
internal fun MosaicBounds.stepped(step: RegionStep): MosaicBounds =
    copy(centerX = centerX + step.dx, centerY = centerY + step.dy, width = width + step.grow, height = height + step.grow).constrained()

/** The picture's box after [step], kept inside the picture (it grows and shrinks about its centre). */
internal fun EditBounds.stepped(step: RegionStep): EditBounds = EditBounds(
    left = left + step.dx - step.grow / 2, top = top + step.dy - step.grow / 2, width = width + step.grow, height = height + step.grow,
).constrained()

/**
 * The canvas's custom actions: "choose the next region" when there is one to choose and the screen has no chooser of its
 * own ([onSelectNext] null when it has: the video editor's region chips), and the steps of the chosen one. None while
 * the canvas takes no edits.
 */
internal fun regionStepActions(
    enabled: Boolean,
    regionCount: Int,
    hasSelection: Boolean,
    onSelectNext: (() -> Unit)?,
    onStep: (RegionStep) -> Unit,
): List<CustomAccessibilityAction> {
    if (!enabled) return emptyList()
    val choose = if (regionCount > 0 && onSelectNext != null) listOf(CustomAccessibilityAction("次の範囲を選ぶ") { onSelectNext(); true }) else emptyList()
    val steps = if (hasSelection) RegionStep.entries.map { step -> CustomAccessibilityAction(step.label) { onStep(step); true } } else emptyList()
    return choose + steps
}

/** The video's region [id] at [timeUs] after [step]; unchanged when it is absent or not shown then. */
internal fun MosaicDocument.stepRegion(id: String, timeUs: Long, step: RegionStep): MosaicDocument {
    if (regions.none { it.id == id && it.activeAt(timeUs) }) return this
    return update(id) { region -> region.withBounds(timeUs, region.boundsAt(timeUs).stepped(step)) }
}

/** The picture's region [id] after [step]. */
internal fun ImageEditDocument.stepRegion(id: Int, step: RegionStep): ImageEditDocument =
    copy(regions = regions.map { if (it.id == id) it.copy(bounds = it.bounds.stepped(step)) else it })

/** The region after [current] in [ids], the first when none is chosen or it is the last. */
internal fun <T> nextRegionOf(ids: List<T>, current: T?): T? {
    if (ids.isEmpty()) return null
    val at = ids.indexOf(current)
    return ids[(at + 1) % ids.size]
}
