package compat

import com.valoser.futacha.shared.ui.toshiaki.toshiakiSelectorCloseTransform
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSelectorShadowAlphaAdd
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPagerGestureAxis
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPagerShouldDeferToDrawer
import com.valoser.futacha.shared.ui.toshiaki.toshiakiDrawerSwipeShouldOpen
import com.valoser.futacha.shared.ui.toshiaki.toshiakiDrawerScrimAlpha
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPagerGestureAxis
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPullGestureAxis
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_PAGER_DIRECTION_RATIO
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DRAWER_SWIPE_TRIGGER_DP
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPullGestureAxis
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSelectorPreviewOffset
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiSelectorWindowPositionProvider
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.valoser.futacha.shared.ui.toshiaki.isCompatSelectorCloseDrop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatibilityTabSelectorMotionTest {
    @Test
    fun dragPopupUsesWindowOriginInsteadOfSelectorAnchor() {
        assertEquals(
            0 to 0,
            ToshiakiSelectorWindowPositionProvider.calculatePosition(
                anchorBounds = IntRect(0, 1_600, 1_080, 1_640),
                windowSize = IntSize(1_080, 1_920),
                layoutDirection = LayoutDirection.Ltr,
                popupContentSize = IntSize(1_080, 1_920)
            ).let { it.x to it.y }
        )
    }

    @Test
    fun dragPreviewUsesRootCoordinatesAndStaysInsideTheWindow() {
        assertEquals(
            100 to 300,
            toshiakiSelectorPreviewOffset(100f, 300f, 1080, 1920, 160, 100).let { it.x to it.y }
        )
        assertEquals(
            920 to 1820,
            toshiakiSelectorPreviewOffset(2_000f, 3_000f, 1080, 1920, 160, 100).let { it.x to it.y }
        )
        assertEquals(
            0 to 0,
            toshiakiSelectorPreviewOffset(-20f, -50f, 1080, 1920, 160, 100).let { it.x to it.y }
        )
    }

    @Test
    fun dropRegionUsesItemTopAndExcludesTheNinetyPercentBoundary() {
        assertTrue(isCompatSelectorCloseDrop(500f, 899f, 1_000f, 1_080f))
        assertFalse(isCompatSelectorCloseDrop(500f, 900f, 1_000f, 1_080f))
        assertFalse(isCompatSelectorCloseDrop(-1f, 800f, 1_000f, 1_080f))
        assertFalse(isCompatSelectorCloseDrop(1_081f, 800f, 1_000f, 1_080f))
    }

    @Test
    fun closeDistanceMatchesReferenceInPortraitAndLandscapeWithoutAnExtraDpMinimum() {
        // At density 3 these selector tops represent 700dp portrait and
        // 300dp landscape. Both must close before the former 128dp minimum.
        for (top in listOf(2_100f, 900f)) {
            val boundary = top * 0.9f
            assertFalse(isCompatSelectorCloseDrop(90f, boundary + 1f, top, 1_080f))
            assertTrue(isCompatSelectorCloseDrop(90f, boundary - 1f, top, 1_080f))
            // Dragging back below the boundary disarms closing again.
            assertFalse(isCompatSelectorCloseDrop(90f, top, top, 1_080f))
        }
    }

    @Test
    fun shadowAndCloseAnimationMatchTargetEndpoints() {
        assertEquals(0f, toshiakiSelectorShadowAlphaAdd(1_000f, 1_000f), 0.0001f)
        assertEquals(0.5f, toshiakiSelectorShadowAlphaAdd(950f, 1_000f), 0.0001f)
        assertEquals(1f, toshiakiSelectorShadowAlphaAdd(900f, 1_000f), 0.0001f)
        assertEquals(1.1f, toshiakiSelectorCloseTransform(0f).scale, 0.0001f)
        assertEquals(0.1f, toshiakiSelectorCloseTransform(1f).scale, 0.0001f)
        assertEquals(-270f, toshiakiSelectorCloseTransform(1f).rotationDegrees, 0.0001f)
    }

    @Test
    fun pagerRequiresARealHorizontalLeadBeforeCapturingTheGesture() {
        assertEquals(
            ToshiakiPagerGestureAxis.UNDECIDED,
            toshiakiPagerGestureAxis(10f, 3f, touchSlopPx = 16f)
        )
        assertEquals(
            // 斜めはリストへ返して縦に送る（参考アプリのViewPagerと同じ。あいもげスレ01a1e1d7）
            ToshiakiPagerGestureAxis.VERTICAL,
            toshiakiPagerGestureAxis(18f, 20f, touchSlopPx = 16f)
        )
        assertEquals(
            ToshiakiPagerGestureAxis.HORIZONTAL,
            toshiakiPagerGestureAxis(32f, 20f, touchSlopPx = 16f)
        )
        assertTrue(32f >= 20f * TOSHIAKI_PAGER_DIRECTION_RATIO)
        assertEquals(
            ToshiakiPagerGestureAxis.VERTICAL,
            toshiakiPagerGestureAxis(20f, 17f, touchSlopPx = 16f)
        )
    }

    @Test
    fun pullRefreshOnlyAcceptsClearlyVerticalGestures() {
        assertEquals(
            ToshiakiPullGestureAxis.UNDECIDED,
            toshiakiPullGestureAxis(8f, 8f, touchSlopPx = 16f)
        )
        assertEquals(
            ToshiakiPullGestureAxis.VERTICAL,
            toshiakiPullGestureAxis(10f, 20f, touchSlopPx = 16f)
        )
        assertEquals(
            ToshiakiPullGestureAxis.REJECTED,
            toshiakiPullGestureAxis(20f, 16f, touchSlopPx = 16f)
        )
        assertEquals(
            ToshiakiPullGestureAxis.REJECTED,
            toshiakiPullGestureAxis(20f, 20f, touchSlopPx = 16f)
        )
    }

    @Test
    fun pagerLeavesTheLeftEdgeGestureToTheDrawer() {
        val edge = TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP.toFloat()
        assertTrue(toshiakiPagerShouldDeferToDrawer(downX = 0f, drawerEdgeWidthPx = edge))
        assertTrue(toshiakiPagerShouldDeferToDrawer(downX = edge, drawerEdgeWidthPx = edge))
        assertFalse(toshiakiPagerShouldDeferToDrawer(downX = edge + 0.1f, drawerEdgeWidthPx = edge))
        assertFalse(toshiakiPagerShouldDeferToDrawer(downX = -1f, drawerEdgeWidthPx = edge))
    }

    @Test
    fun drawerOpensAfterShortEdgeTravelButNotFromTheSecondColumn() {
        val edge = TOSHIAKI_DRAWER_EDGE_GESTURE_WIDTH_DP.toFloat()
        val trigger = TOSHIAKI_DRAWER_SWIPE_TRIGGER_DP.toFloat()
        assertTrue(
            toshiakiDrawerSwipeShouldOpen(
                startX = 1f,
                totalDx = trigger,
                totalDy = 0f,
                edgeWidthPx = edge,
                triggerPx = trigger
            )
        )
        assertFalse(
            toshiakiDrawerSwipeShouldOpen(
                startX = 145f,
                totalDx = trigger,
                totalDy = 0f,
                edgeWidthPx = edge,
                triggerPx = trigger
            )
        )
        assertFalse(
            toshiakiDrawerSwipeShouldOpen(
                startX = 1f,
                totalDx = trigger - 1f,
                totalDy = 0f,
                edgeWidthPx = edge,
                triggerPx = trigger
            )
        )
    }

    @Test
    fun drawerScrimHasTheSameAlphaDuringPreviewAndAfterSettling() {
        assertEquals(0f, toshiakiDrawerScrimAlpha(0f), 0.0001f)
        assertEquals(0.16f, toshiakiDrawerScrimAlpha(0.5f), 0.0001f)
        assertEquals(0.32f, toshiakiDrawerScrimAlpha(1f), 0.0001f)
        assertEquals(0.32f, toshiakiDrawerScrimAlpha(2f), 0.0001f)
    }
}
