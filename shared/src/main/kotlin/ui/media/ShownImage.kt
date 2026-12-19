package com.valoser.futacha.shared.ui.media

import androidx.compose.ui.graphics.ImageBitmap

/**
 * An image on screen with what it was drawn from ([of]): an editor confirms or saves only while [of] is what it would
 * draw now. A render that is still running, or one that failed, leaves an older image on screen; a check of the newest
 * edit alone then confirmed or saved what the person had not seen.
 */
internal class ShownImage<K>(val of: K, val image: ImageBitmap) {
    fun isOf(now: K): Boolean = of == now
}
