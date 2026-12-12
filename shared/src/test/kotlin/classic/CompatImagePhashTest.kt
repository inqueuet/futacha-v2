package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CompatImagePhashTest {
    @Test
    fun thresholdDefaultsAndGuideMatchTheReferenceImageNgDialog() {
        assertEquals(8, ClassicImagePhash.DEFAULT_THRESHOLD)
        assertEquals(0, ClassicImagePhash.MIN_THRESHOLD)
        assertEquals(16, ClassicImagePhash.MAX_THRESHOLD)
        assertEquals(
            listOf(
                "0" to "同一画像",
                "1～5" to "ほぼ同一（リサイズ・JPEG差分）",
                "6～10" to "軽微編集",
                "11～20" to "類似",
                "20以上" to "別画像"
            ),
            ClassicImagePhash.thresholdGuideRows
        )
        assertEquals("NG画像判定中... 3/10", ClassicImagePhash.progressLabel(3, 10))
        assertEquals("NG画像判定中... 10/10", ClassicImagePhash.progressLabel(99, 10))
    }

    @Test
    fun matchesReferenceShapeAndDistanceRules() {
        val pixels = IntArray(32 * 32) { 0xff336699.toInt() }
        val hash = ClassicImagePhash.computeFromArgbPixels(pixels)
        assertNotNull(hash)
        assertEquals(16, hash.length)
        assertEquals(hash, ClassicImagePhash.computeFromArgbPixels(pixels.copyOf()))
        assertEquals(0, ClassicImagePhash.hammingDistance(hash, hash))
        assertTrue(ClassicImagePhash.isSimilar(hash, hash, ClassicImagePhash.DEFAULT_THRESHOLD))
    }

    @Test
    fun rejectsMalformedPixelBuffersAndHashes() {
        assertEquals(null, ClassicImagePhash.computeFromArgbPixels(IntArray(1)))
        assertEquals(Int.MAX_VALUE, ClassicImagePhash.hammingDistance("bad", "00"))
        assertEquals(Int.MAX_VALUE, ClassicImagePhash.hammingDistance("gg", "00"))
    }

    @Test
    fun persistentCacheKeysAreStableAndHashesAreValidated() {
        val url = "https://may.2chan.net/b/src/123.jpg"
        assertEquals(classicImagePhashCachePreferenceKey(url), classicImagePhashCachePreferenceKey(url))
        assertTrue(classicImagePhashCachePreferenceKey(url).startsWith("compat.imagePhash."))
        assertTrue(isValidCompatImagePhash("0123456789abcdef"))
        assertEquals(false, isValidCompatImagePhash("not-a-hash"))
    }
}
