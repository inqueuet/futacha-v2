package com.valoser.futacha.shared.ui.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HighQualityThumbnailTest {
    private val original = "https://img.2chan.net/b/src/1790640387139.jpg"
    private val thumbnail = "https://img.2chan.net/b/thumb/1790640387139s.jpg"

    private fun plan(
        mode: HighQualityThumbnailMode = HighQualityThumbnailMode.CACHED,
        originalUrl: String? = original,
        thumbnailUrl: String? = thumbnail,
        width: Int? = 250,
        height: Int? = 249,
        box: Int = 875,
        sizeBytes: Long? = 78_559,
        crop: Boolean = false
    ) = planHighQualityThumbnail(
        mode = mode,
        originalUrl = originalUrl,
        thumbnailUrl = thumbnailUrl,
        thumbnailWidthPx = width,
        thumbnailHeightPx = height,
        boxWidthPx = box,
        boxHeightPx = box,
        originalSize = OriginalSize.ofPost(originalUrl, sizeBytes),
        crop = crop
    )

    @Test
    fun defaultModeFetchesOnUnmeteredNetworksAndReadsStoredLabels() {
        assertEquals(HighQualityThumbnailMode.UNMETERED, HighQualityThumbnailMode.DEFAULT)
        assertEquals(HighQualityThumbnailMode.UNMETERED, HighQualityThumbnailMode.fromStored(null))
        assertEquals(HighQualityThumbnailMode.UNMETERED, HighQualityThumbnailMode.fromStored("unknown"))
        HighQualityThumbnailMode.entries.forEach { mode ->
            assertEquals(mode, HighQualityThumbnailMode.fromStored(mode.storedValue))
            assertEquals(mode, HighQualityThumbnailMode.fromStored(mode.label))
        }
    }

    @Test
    fun stretchedThumbnailIsUpgradedToTheDisplayedSizeWithoutTraffic() {
        val result = assertNotNull(plan())
        assertEquals(original, result.url)
        assertEquals(OriginalNetwork.NEVER, result.network)
        assertEquals(875, result.widthPx)
        assertEquals(872, result.heightPx)
        assertFalse(result.allowAnimation)
    }

    /** あいもげ never states a size: fetched on an unmetered line only, whatever the setting, and never without a limit. */
    @Test
    fun anOriginalWhoseSiteNeverStatesItsSizeIsFetchedOnAnUnmeteredLineWithALimit() {
        val aimoge = "https://storage.nijiurachan.net/x/attachments/1.png"
        for ((mode, network) in mapOf(
            HighQualityThumbnailMode.CACHED to OriginalNetwork.NEVER,
            HighQualityThumbnailMode.UNMETERED to OriginalNetwork.UNMETERED,
            HighQualityThumbnailMode.ALWAYS to OriginalNetwork.UNMETERED,
        )) {
            val plan = assertNotNull(plan(mode = mode, originalUrl = aimoge, sizeBytes = null), mode.name)
            assertEquals(network, plan.network, mode.name)
            assertEquals(HIGH_QUALITY_THUMBNAIL_MAX_NETWORK_BYTES, plan.downloadLimitBytes, mode.name)
        }
        assertNull(plan(mode = HighQualityThumbnailMode.OFF, originalUrl = aimoge, sizeBytes = null))
    }

    /** Futaba states sizes: one missing there (an archive's copy) is not known, and is not fetched. */
    @Test
    fun aSizeMissingOnASiteThatStatesThemIsNeverFetched() {
        for (url in listOf(original, "https://board.futakuro.com/may/src/1.png")) {
            val plan = assertNotNull(plan(mode = HighQualityThumbnailMode.ALWAYS, originalUrl = url, sizeBytes = null), url)
            assertEquals(OriginalNetwork.NEVER, plan.network, url)
        }
        val stated = assertNotNull(plan(mode = HighQualityThumbnailMode.ALWAYS))
        assertEquals(OriginalNetwork.ALWAYS, stated.network)
        assertNull(stated.downloadLimitBytes, "a stated size shares the viewer's transfer as before")
    }

    /** One refused for its size is the same when asked again: it is not tried a second time after a wait. */
    @Test
    fun anOriginalOverTheLimitIsNotTriedAgain() {
        assertFalse(isTransientHighQualityFailure(com.valoser.futacha.shared.media.source.OriginalMediaOverLimit()))
        assertFalse(isTransientHighQualityFailure(okio.IOException("x", com.valoser.futacha.shared.media.source.OriginalMediaOverLimit())))
        assertTrue(isTransientHighQualityFailure(okio.IOException("cut off")))
    }

    @Test
    fun offModeAndNearlyUnscaledThumbnailsKeepTheThumbnail() {
        assertNull(plan(mode = HighQualityThumbnailMode.OFF))
        // 5 catalog columns on a 411dp screen draw a 250px thumbnail at ~265px.
        assertNull(plan(box = 265))
        assertNull(plan(box = 374))
        assertNotNull(plan(box = 375))
    }

    @Test
    fun sourcesWithoutALargerStillAreNotUpgraded() {
        // An original of at most 250px is served unshrunk as its own thumbnail.
        assertNull(plan(width = 200, height = 120))
        assertNull(plan(originalUrl = "https://img.2chan.net/b/src/1790640387139.webm"))
        assertNull(plan(originalUrl = "https://example.com/src/1790640387139.jpg"))
        assertNull(plan(originalUrl = "file:///data/auto_save/src/1790640387139.jpg"))
        assertNull(plan(thumbnailUrl = original))
        assertNull(plan(thumbnailUrl = null))
        assertNull(plan(width = null))
    }

    @Test
    fun networkNeedsPermissionAndAStatedSizeWithinTheLimit() {
        fun network(mode: HighQualityThumbnailMode, sizeBytes: Long?) = assertNotNull(plan(mode = mode, sizeBytes = sizeBytes)).network
        assertEquals(OriginalNetwork.UNMETERED, network(HighQualityThumbnailMode.UNMETERED, 78_559))
        assertEquals(OriginalNetwork.ALWAYS, network(HighQualityThumbnailMode.ALWAYS, HIGH_QUALITY_THUMBNAIL_MAX_NETWORK_BYTES))
        // Unknown or large files still use a cached original, never a download.
        for (mode in listOf(HighQualityThumbnailMode.UNMETERED, HighQualityThumbnailMode.ALWAYS)) {
            assertEquals(OriginalNetwork.NEVER, network(mode, null))
            assertEquals(OriginalNetwork.NEVER, network(mode, HIGH_QUALITY_THUMBNAIL_MAX_NETWORK_BYTES + 1))
        }
    }

    /** The line is asked at the request, so a plan made on Wi-Fi does not download after the change to a metered line. */
    @Test
    fun theLineIsTheOneOfTheMomentOfTheRequest() {
        assertEquals(listOf(false, false, true), OriginalNetwork.entries.map { it.mayUse(unmeteredNow = false) })
        assertEquals(listOf(false, true, true), OriginalNetwork.entries.map { it.mayUse(unmeteredNow = true) })
    }

    @Test
    fun croppedSlotsRequestEnoughPixelsToFillTheSlot() {
        val fit = assertNotNull(plan(width = 250, height = 141, box = 700))
        assertEquals(700, fit.widthPx)
        assertEquals(395, fit.heightPx)
        val crop = assertNotNull(plan(width = 250, height = 141, box = 700, crop = true))
        assertEquals(1241, crop.widthPx)
        assertEquals(700, crop.heightPx)
    }
}
