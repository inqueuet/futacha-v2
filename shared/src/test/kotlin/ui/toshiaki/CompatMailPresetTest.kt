package ui.compat

import com.valoser.futacha.shared.ui.toshiaki.applyCompatMailPreset
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostMailPresets
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostResetFields
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostResetFields
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import kotlin.test.Test
import kotlin.test.assertEquals

class CompatMailPresetTest {
    @Test
    fun buildShowsIdIpAndSageWhileReplyShowsOnlySage() {
        assertEquals(listOf("ID表示", "IP表示", "sage"), toshiakiPostMailPresets(isBuild = true))
        assertEquals(listOf("sage"), toshiakiPostMailPresets(isBuild = false))
    }

    @Test
    fun replyFormKeepsAllThreeMailPresetsFunctional() {
        assertEquals("id表示", applyCompatMailPreset("sage", "ID表示", isBuild = false))
        assertEquals("ip表示", applyCompatMailPreset("id表示", "IP表示", isBuild = false))
        assertEquals("sage", applyCompatMailPreset("foo", "sage", isBuild = false))
        assertEquals("sage", applyCompatMailPreset("foo sage", "sage", isBuild = false))
    }

    @Test
    fun buildFormPreservesLegacyPresetReplacement() {
        assertEquals("id表示", applyCompatMailPreset("foo", "ID表示", isBuild = true))
        assertEquals("ip表示", applyCompatMailPreset("foo", "IP表示", isBuild = true))
        assertEquals("sage", applyCompatMailPreset("foo", "sage", isBuild = true))
    }

    @Test
    fun resetClearsBuildContentButRestoresTheOpeningReplyDraft() {
        val initial = ClassicReplyDraft(
            tabKey = "tab",
            name = "name",
            email = "sage",
            subject = "subject",
            comment = "comment",
            deleteKey = "old-key",
            updatedAtEpochMillis = 1L
        )
        assertEquals(
            ToshiakiPostResetFields("", "", "", "", "edited-key"),
            toshiakiPostResetFields(isBuild = true, currentDeleteKey = "edited-key", initialDraft = initial)
        )
        assertEquals(
            ToshiakiPostResetFields("name", "sage", "subject", "comment", "old-key"),
            toshiakiPostResetFields(isBuild = false, currentDeleteKey = "edited-key", initialDraft = initial)
        )
    }
}
