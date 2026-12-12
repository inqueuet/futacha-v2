package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.threadImageSearchDialogTargets

class ThreadImageSearchPreferencesTest {
    private val png = "https://may.2chan.net/b/src/fixture.png"
    private val gif = "https://may.2chan.net/b/src/fixture.gif"

    @Test fun absentSelectionAndModePreferencePreserveTheExistingThirteenChoices() {
        assertEquals(ToshiakiImageSearchTarget.entries.toList(), threadImageSearchDialogTargets(png, null, null))
    }

    @Test fun modePreferenceCannotReplaceOrAddToAnExplicitSharedSelection() {
        assertEquals(listOf(ToshiakiImageSearchTarget.LENS_FILE, ToshiakiImageSearchTarget.IQDB_URL),
            threadImageSearchDialogTargets(png, "lens.file|iqdb.url", ToshiakiImageSearchTarget.GOOGLE_URL))
    }

    @Test fun supportedPreferredTargetMovesFirstWithoutRemovingOrDuplicatingAnyOtherChoice() {
        val chosen = listOf(ToshiakiImageSearchTarget.GOOGLE_URL, ToshiakiImageSearchTarget.ASCII2D_URL,
            ToshiakiImageSearchTarget.IQDB_URL)
        assertEquals(listOf(chosen[1], chosen[0], chosen[2]), threadImageSearchDialogTargets(
            png, "google.url|ascii2d.url|iqdb.url|ascii2d.url", ToshiakiImageSearchTarget.ASCII2D_URL))
    }

    @Test fun ascii2dPreferenceOnAGifLeavesEveryOtherSupportedChoiceAvailable() {
        val targets = threadImageSearchDialogTargets(gif, null, ToshiakiImageSearchTarget.ASCII2D_URL)
        assertEquals(ToshiakiImageSearchTarget.entries.filter { it != ToshiakiImageSearchTarget.ASCII2D_URL }, targets)
        assertEquals(12, targets.size)
        assertFalse(ToshiakiImageSearchTarget.ASCII2D_URL in targets)
        assertEquals(listOf(ToshiakiImageSearchTarget.LENS_FILE), threadImageSearchDialogTargets(
            gif, "lens.file|ascii2d.url", ToshiakiImageSearchTarget.ASCII2D_URL))
    }

    @Test fun deliberatelyEmptyAndUnsupportedSelectionsStayEmptyAndLegacyChoicesStillMigrate() {
        listOf("", "unknown").forEach { raw ->
            assertTrue(threadImageSearchDialogTargets(png, raw, ToshiakiImageSearchTarget.GOOGLE_URL).isEmpty())
        }
        assertTrue(threadImageSearchDialogTargets(gif, "ascii2d.url", ToshiakiImageSearchTarget.ASCII2D_URL).isEmpty())
        assertEquals(listOf(ToshiakiImageSearchTarget.TINEYE_URL, ToshiakiImageSearchTarget.IQDB_URL),
            threadImageSearchDialogTargets(png, "TinEye Search|IQDB Search", ToshiakiImageSearchTarget.GOOGLE_URL))
        listOf("file:///private/a.png", "content://photos/a.png", "https://may.2chan.net/b/src/a.webm").forEach { url ->
            assertTrue(threadImageSearchDialogTargets(url, null, ToshiakiImageSearchTarget.GOOGLE_URL).isEmpty())
        }
    }
}
