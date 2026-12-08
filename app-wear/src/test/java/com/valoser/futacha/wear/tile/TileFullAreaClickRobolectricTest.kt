package com.valoser.futacha.wear.tile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TileFullAreaClickRobolectricTest {
    @Test
    fun theOutermostElementOpensTheApp() {
        val device = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(192)
            .setScreenHeightDp(192)
            .setScreenDensity(2f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()
        val layout = buildFutachaTileLayout(
            ApplicationProvider.getApplicationContext<Context>(), device, "新着 1\n監視 0", "スレ"
        )
        // primaryLayout's outermost element is a full-screen Column.
        val outer = layout as LayoutElementBuilders.Column
        assertEquals(TILE_CLICK_ID, outer.modifiers?.clickable?.id)
        // The id a tile already on the watch face sends.
        assertEquals("open_futacha_wear", TILE_CLICK_ID)
    }
}
