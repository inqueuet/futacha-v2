package com.valoser.futacha.shared.ui.image

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThumbnailGifAnimationSettingTest {
    @Test
    fun animationIsOnUnlessTurnedOff() {
        assertTrue(thumbnailGifAnimationEnabled(null))
        assertTrue(thumbnailGifAnimationEnabled("ON"))
        assertFalse(thumbnailGifAnimationEnabled("OFF"))
        assertFalse(thumbnailGifAnimationEnabled(" off "))
    }

    @Test
    fun theAnimationIsPartOfTheCacheKey() {
        val plan = HighQualityThumbnailPlan("https://may.2chan.net/b/src/1.gif", OriginalNetwork.NEVER, 100, 100, false, null)
        assertTrue(highQualityThumbnailMemoryKey(plan) != highQualityThumbnailMemoryKey(plan.copy(allowAnimation = true)))
    }

    /** Only a kind of picture that can move is held still; a video keeps its own decoder, which reads its first frame. */
    @Test
    fun onlyAPictureThatCanMoveIsHeldStill() {
        for (url in listOf("https://dec.2chan.net/up2/src/fu1.gif", "https://x/a.GIF?1", "https://x/a.webp#compat-reload=2", "https://x/a.png"))
            assertTrue(mayBeMovingPicture(url), url)
        for (url in listOf(null, "", "https://x/1s.jpg", "https://x/a.webm", "https://x/a.mp4", "https://x/gif/a.jpg"))
            assertTrue(!mayBeMovingPicture(url), "$url")
    }

    /** A picture held still is remembered apart from the one that moves, and one not held is asked for as before. */
    @Test
    fun aStillPictureHasItsOwnDecoderAndItsOwnPlaceInMemory() {
        fun request(still: Boolean) = coil3.request.ImageRequest.Builder(android.content.ContextWrapper(null)).data("https://x/a.gif").stillPicture(still).build()
        val moving = request(false)
        val held = request(true)
        assertTrue(moving.decoderFactory == null && moving.memoryCacheKeyExtras.isEmpty())
        assertTrue(held.decoderFactory is coil3.decode.BitmapFactoryDecoder.Factory)
        assertTrue(held.memoryCacheKeyExtras.isNotEmpty())
    }
}
