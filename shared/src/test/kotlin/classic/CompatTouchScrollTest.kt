package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.ui.toshiaki.ToshiakiTouchScrollAction
import com.valoser.futacha.shared.ui.toshiaki.toshiakiTouchScrollAction
import kotlin.test.Test
import kotlin.test.assertEquals

class CompatTouchScrollTest {
    @Test
    fun upperAndLowerThirdsPageWithoutChangingCenterTaps() {
        assertEquals(ToshiakiTouchScrollAction.PAGE_UP, toshiakiTouchScrollAction(99f, 300f))
        assertEquals(ToshiakiTouchScrollAction.NONE, toshiakiTouchScrollAction(150f, 300f))
        assertEquals(ToshiakiTouchScrollAction.PAGE_DOWN, toshiakiTouchScrollAction(250f, 300f))
        assertEquals(ToshiakiTouchScrollAction.NONE, toshiakiTouchScrollAction(-1f, 300f))
    }

    // 参考アプリ はタップ（指がほぼ動かない）の時だけ1画面送る。ドラッグの後には送らない（あいもげスレ01a1e1d7）。
    @kotlin.test.Test
    fun onlyATapPages() {
        kotlin.test.assertFalse(com.valoser.futacha.shared.ui.toshiaki.toshiakiTouchScrollMoved(androidx.compose.ui.geometry.Offset(3f, 4f), 18f))
        kotlin.test.assertTrue(com.valoser.futacha.shared.ui.toshiaki.toshiakiTouchScrollMoved(androidx.compose.ui.geometry.Offset(0f, 300f), 18f))
        kotlin.test.assertTrue(com.valoser.futacha.shared.ui.toshiaki.toshiakiTouchScrollMoved(androidx.compose.ui.geometry.Offset(15f, 15f), 18f))
    }
}
