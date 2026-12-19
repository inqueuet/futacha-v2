package com.valoser.futacha.shared.ui.media

import com.valoser.futacha.shared.media.edit.EditBounds
import com.valoser.futacha.shared.media.edit.EditRegion
import com.valoser.futacha.shared.media.edit.ImageEditDocument
import com.valoser.futacha.shared.media.video.model.MosaicBounds
import com.valoser.futacha.shared.media.video.model.MosaicDocument
import com.valoser.futacha.shared.media.video.model.MosaicRegion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A region is chosen, moved and sized without touch, a step at a time, and stays inside the picture. Before, the editors'
 * canvases took these only by touch.
 */
class RegionStepActionsTest {
    @Test fun theActionsFollowWhatCanBeDone() {
        fun labels(enabled: Boolean, count: Int, chosen: Boolean, chooser: Boolean) =
            regionStepActions(enabled, count, chosen, if (chooser) ({}) else null) {}.map { it.label }
        assertEquals(emptyList<String>(), labels(false, 2, true, true))
        assertEquals(listOf("次の範囲を選ぶ"), labels(true, 2, false, true))
        assertEquals(listOf("次の範囲を選ぶ") + RegionStep.entries.map { it.label }, labels(true, 2, true, true))
        assertEquals(RegionStep.entries.map { it.label }, labels(true, 2, true, false))
        assertEquals(emptyList<String>(), labels(true, 0, false, true))
    }

    @Test fun anActionDoesWhatItSays() {
        var chosen = 0
        val moved = mutableListOf<RegionStep>()
        regionStepActions(true, 1, true, { chosen++ }) { moved += it }.forEach { it.action() }
        assertEquals(1, chosen)
        assertEquals(RegionStep.entries.toList(), moved.toList())
    }

    @Test fun theNextRegionGoesRound() {
        assertEquals<Int?>(null, nextRegionOf(emptyList<Int>(), null))
        assertEquals(1, nextRegionOf(listOf(1, 2, 3), null))
        assertEquals(3, nextRegionOf(listOf(1, 2, 3), 2))
        assertEquals(1, nextRegionOf(listOf(1, 2, 3), 3))
        assertEquals(1, nextRegionOf(listOf(1, 2, 3), 9))
    }

    @Test fun aStepMovesTheChosenRegionAndKeepsItInsideThePicture() {
        val picture = ImageEditDocument(regions = listOf(EditRegion(1, EditBounds(.25f, .25f, .5f, .5f)), EditRegion(2)))
        val right = picture.stepRegion(1, RegionStep.Right)
        assertEquals(.30f, right.regions[0].bounds.left, 1e-4f)
        assertEquals(picture.regions[1], right.regions[1])
        var atEdge = picture
        repeat(40) { atEdge = atEdge.stepRegion(1, RegionStep.Left) }
        assertEquals(0f, atEdge.regions[0].bounds.left)
        var big = picture
        repeat(40) { big = big.stepRegion(1, RegionStep.Larger) }
        assertEquals(EditBounds(0f, 0f, 1f, 1f), big.regions[0].bounds)

        val video = MosaicDocument(listOf(MosaicRegion(id = "a", startUs = 0, endUs = 1_000_000).withBounds(0, MosaicBounds.DEFAULT)))
        val up = video.stepRegion("a", 0, RegionStep.Up)
        assertEquals(.45f, up.regions[0].boundsAt(0).centerY, 1e-4f)
        assertEquals(video, video.stepRegion("a", 2_000_000, RegionStep.Up), "a region not shown then is left as it is")
        var small = video
        repeat(40) { small = small.stepRegion("a", 0, RegionStep.Smaller) }
        assertTrue(small.regions[0].boundsAt(0).width >= .025f)
    }
}
