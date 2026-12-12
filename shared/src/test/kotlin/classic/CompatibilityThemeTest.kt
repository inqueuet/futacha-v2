package compat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostQuotesOwnPost
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPaletteFor
import com.valoser.futacha.shared.ui.toshiaki.toshiakiLoadingColor
import com.valoser.futacha.shared.ui.toshiaki.toshiakiLoadingUsesIcon
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPopupContent
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPopupSurface
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSaidaneColor
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSearchBarColors
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSettingsCategoryColor
import com.valoser.futacha.shared.ui.toshiaki.toshiakiUsesDarkStatusBarIcons
import com.valoser.futacha.shared.ui.toshiaki.statusBarColor
import com.valoser.futacha.shared.ui.toshiaki.navigationBarColor
import com.valoser.futacha.shared.ui.toshiaki.toshiakiUsesDarkSystemBarIcons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatibilityThemeTest {
    @Test
    fun settingsAndDialogTextRemainOpaqueAndReadableWithEveryLegacyTextPreference() {
        listOf(null, "モノクロ", "ふたば", "ブルー", "ピンク", "ブラック").forEach { theme ->
            listOf(null, "白", "薄い灰", "濃い灰", "黒").forEach { preference ->
                val palette = toshiakiPaletteFor(theme, preference)
                listOf(palette.uiPrimaryText, palette.uiSecondaryText,
                    toshiakiSettingsCategoryColor(palette)).forEach { text ->
                    assertEquals(1f, text.alpha)
                    listOf(palette.background, palette.menuSurface, palette.dialogSurface).forEach { background ->
                        val contrast = (maxOf(text.luminance(), background.luminance()) + 0.05f) /
                            (minOf(text.luminance(), background.luminance()) + 0.05f)
                        assertTrue(contrast >= 4.5f, "$theme / $preference UI text contrast: $contrast")
                    }
                }
            }
        }
    }

    @Test
    fun searchBarQueryAndHintRemainOpaqueAndReadableInEveryTheme() {
        listOf(null, "モノクロ", "ふたば", "ブルー", "ピンク", "ブラック").forEach { theme ->
            listOf(null, "白", "薄い灰", "濃い灰", "黒").forEach { preference ->
                val colors = toshiakiSearchBarColors(toshiakiPaletteFor(theme, preference))
                assertEquals(1f, colors.container.alpha)
                listOf(colors.content, colors.hint).forEach { text ->
                    assertEquals(1f, text.alpha)
                    val contrast = (maxOf(text.luminance(), colors.container.luminance()) + 0.05f) /
                        (minOf(text.luminance(), colors.container.luminance()) + 0.05f)
                    assertTrue(contrast >= 4.5f, "$theme / $preference search bar text contrast: $contrast")
                }
            }
        }
    }

    @Test
    fun selfPostAndSelfQuoteClassificationMatchesReferenceHeaderPositions() {
        val own = setOf("123")
        val ownPost = ClassicPostSnapshot(0, "123", timestamp = "", messageHtml = "本文")
        val directReply = ClassicPostSnapshot(1, "124", timestamp = "", messageHtml = ">>123\n返信")
        val unrelated = ClassicPostSnapshot(2, "125", timestamp = "", messageHtml = ">>999\n返信")

        assertFalse(toshiakiPostQuotesOwnPost(ownPost, own))
        assertEquals(true, toshiakiPostQuotesOwnPost(directReply, own))
        assertFalse(toshiakiPostQuotesOwnPost(unrelated, own))
    }

    @Test
    fun searchHighlightsMatchEveryTargetThemeBranch() {
        val expectedRows = mapOf(
            "モノクロ" to Color(0xFFDDDDDD),
            "ふたば" to Color(0xFFEEC0A3),
            "ブルー" to Color(0xFFD4E7F0),
            "ピンク" to Color(0xFFF2E0E9),
            "ブラック" to Color(0xFF3C3030),
            null to Color(0xFFE0F2F1)
        )
        expectedRows.forEach { (theme, expected) ->
            assertEquals(expected, toshiakiPaletteFor(theme).searchResultBackground)
        }
        assertEquals(Color(0xFF005AA1), toshiakiPaletteFor("ブラック").searchTextHighlight)
        assertEquals(Color(0xFF005CE6), toshiakiPaletteFor(null).fileName)
        assertEquals(Color(0xFF008CE6), toshiakiPaletteFor("ブラック").fileName)
        assertEquals(Color(0xFFFFA500), toshiakiPaletteFor("ふたば").searchTextHighlight)
        assertEquals(Color(0xFFFFA500), toshiakiPaletteFor(null).searchTextHighlight)
        assertEquals(Color(0xFFBEBEBE), toshiakiPaletteFor("ブラック").text)
        assertEquals(Color.White, toshiakiPaletteFor("ふたば", "白").text)
        assertEquals(Color(0xFFCC1105), toshiakiPaletteFor("ふたば").identityTotal)
        assertEquals(Color(0xFFFC1105), toshiakiPaletteFor("ブラック").identityTotal)
        assertEquals(Color(0xFF007551), toshiakiPaletteFor("ブラック").headerAuthor)
        assertEquals(Color(0xFF91CAC3), toshiakiPaletteFor(null).newReplyBackground)
        assertEquals(Color.White, toshiakiPaletteFor(null).newReplyContent)
    }

    @Test
    fun statusBarIconContrastUsesChromeRatherThanPostTextColor() {
        assertFalse(toshiakiUsesDarkStatusBarIcons(toshiakiPaletteFor("ふたば")))
        assertFalse(toshiakiUsesDarkStatusBarIcons(toshiakiPaletteFor("ふたば", "白")))
        assertFalse(toshiakiUsesDarkStatusBarIcons(toshiakiPaletteFor("ブラック")))
    }

    @Test
    fun osBarsContinueTheToolbarColourAndKeepReadableIcons() {
        listOf(null, "モノクロ", "ふたば", "ブルー", "ピンク", "ブラック").forEach { theme ->
            val palette = toshiakiPaletteFor(theme)
            assertEquals(palette.chrome, palette.statusBarColor(), theme)
            assertEquals(palette.chrome, palette.navigationBarColor(false), theme)
            assertEquals(palette.background, palette.navigationBarColor(true), theme)
            listOf(palette.statusBarColor(), palette.navigationBarColor(false), palette.navigationBarColor(true))
                .forEach { background ->
                    val icon = if (toshiakiUsesDarkSystemBarIcons(background)) Color.Black else Color.White
                    val contrast = (maxOf(icon.luminance(), background.luminance()) + 0.05f) /
                        (minOf(icon.luminance(), background.luminance()) + 0.05f)
                    assertTrue(contrast >= 4.5f, "$theme OS icons have contrast $contrast")
                }
        }
    }

    @Test
    fun popupColorsFollowBlackThemeWithoutChangingLegacyLightPopup() {
        val light = toshiakiPaletteFor(null)
        val black = toshiakiPaletteFor("ブラック")

        assertEquals(Color(0xFFFAFAFA), toshiakiPopupSurface(light))
        assertEquals(Color(0xFF4C4C4C), toshiakiPopupContent(light))
        assertEquals(Color(0xFF1E1E1E), toshiakiPopupSurface(black))
        assertEquals(Color(0xFFDDDDDD), toshiakiPopupContent(black))
        assertEquals(
            Color(0xFFDDDDDD),
            toshiakiPopupContent(toshiakiPaletteFor("ブラック", "黒"))
        )
        assertEquals(
            Color(0xFF4C4C4C),
            toshiakiPopupContent(toshiakiPaletteFor("モノクロ", "白"))
        )
        assertEquals(Color(0xFF424242), black.dialogSurface)
        assertEquals(Color.White, light.dialogSurface)
        assertEquals(black.uiPrimaryText, toshiakiSettingsCategoryColor(black))
    }

    @Test
    fun baseColorsMatchTheReferenceResources() {
        val expected = mapOf(
            null to Triple(Color(0xFF009688), Color(0xFFE6E6E6), Color(0xFF333333)),
            "モノクロ" to Triple(Color(0xFF222222), Color(0xFFE6E6E6), Color(0xFF333333)),
            "ふたば" to Triple(Color(0xFF542D24), Color(0xFFFFFFEE), Color(0xFF800000)),
            "ブルー" to Triple(Color(0xFF03A9F4), Color(0xFFFBFBFB), Color(0xFF333333)),
            "ピンク" to Triple(Color(0xFFE91E63), Color(0xFFFAFAFA), Color(0xFF333333)),
            "ブラック" to Triple(Color.Black, Color.Black, Color(0xFFBEBEBE))
        )
        expected.forEach { (name, colors) ->
            val palette = toshiakiPaletteFor(name)
            assertEquals(colors.first, palette.chrome, name)
            assertEquals(colors.second, palette.background, name)
            assertEquals(colors.third, palette.text, name)
        }
        assertEquals(Color(0xFF009688), toshiakiPaletteFor(null).statusBarColor())
        assertEquals(Color(0xFF26A69A), toshiakiPaletteFor(null).accent)
        assertEquals(Color.Black, toshiakiPaletteFor("ブラック").statusBarColor())
        assertEquals(Color.White, toshiakiPaletteFor("ブラック").accent)
        assertEquals(Color.White, toshiakiPaletteFor("ブラック").inputCursor)
        assertEquals(Color(0xFF117743), toshiakiPaletteFor("ふたば").inputCursor)
        listOf(
            "default" to null,
            "mono" to "モノクロ",
            "futaba" to "ふたば",
            "blue" to "ブルー",
            "pink" to "ピンク",
            "black" to "ブラック"
        ).forEach { (raw, display) ->
            assertEquals(
                toshiakiPaletteFor(display),
                toshiakiPaletteFor(raw),
                raw
            )
        }
    }

    @Test
    fun loadingArtworkUsesTheDedicatedColorsFromReference() {
        data class Expected(val theme: String?, val icon: Color, val progress: Color)
        listOf(
            Expected(null, Color(0xFF00A499), Color(0xFF00A499)),
            Expected("モノクロ", Color(0xFF2D2D2D), Color(0xFF5D5D5D)),
            Expected("ふたば", Color(0xFF673C2F), Color(0xFF673C2F)),
            Expected("ブルー", Color(0xFF00B8F6), Color(0xFF00B8F6)),
            Expected("ピンク", Color(0xFFEF3A76), Color(0xFFEF3A76)),
            Expected("ブラック", Color(0xFF2D2D2D), Color.White)
        ).forEach { expected ->
            val palette = toshiakiPaletteFor(expected.theme)
            assertEquals(expected.icon, toshiakiLoadingColor(palette, "アイコン"), expected.theme)
            assertEquals(expected.icon, toshiakiLoadingColor(palette, "icon"), expected.theme)
            assertEquals(expected.progress, toshiakiLoadingColor(palette, "デフォルト"), expected.theme)
            assertEquals(expected.progress, toshiakiLoadingColor(palette, "default"), expected.theme)
            assertEquals(expected.progress, toshiakiLoadingColor(palette, null), expected.theme)
        }
        assertEquals(true, toshiakiLoadingUsesIcon("icon"))
        assertEquals(true, toshiakiLoadingUsesIcon("アイコン"))
        assertEquals(false, toshiakiLoadingUsesIcon("default"))
    }

    @Test
    fun closedThreadUndoActionUsesEveryReferenceThemeAttribute() {
        val expected = mapOf(
            null to Color(0xFFFFF176),
            "モノクロ" to Color(0xFFDDDDDD),
            "ふたば" to Color(0xFFFFCC00),
            "ブルー" to Color(0xFFFFF176),
            "ピンク" to Color(0xFFFFF176),
            "ブラック" to Color(0xFFFFF176)
        )
        expected.forEach { (theme, color) ->
            assertEquals(color, toshiakiPaletteFor(theme).closedThreadUndoAction, theme)
        }
    }

    @Test
    fun threadHeaderAndBodyColorsMatchReference() {
        listOf(null, "モノクロ", "ふたば", "ブルー", "ピンク").forEach { theme ->
            val palette = toshiakiPaletteFor(theme)
            assertEquals(Color(0xFFCC1105), palette.headerSubject, theme)
            assertEquals(Color(0xFF117743), palette.headerAuthor, theme)
            assertEquals(Color(0xFF005CE6), palette.headerEmail, theme)
            assertEquals(Color(0xFF005CE6), palette.headerSelfPost, theme)
            assertEquals(Color(0xFFF48FB1), palette.headerSelfQuote, theme)
            assertEquals(Color(0xFF117743), palette.headerQuoteAdd, theme)
            assertEquals(Color(0xFF333333), palette.headerSubtext, theme)
            assertEquals(Color(0xFF009688), palette.bodyLink, theme)
            assertEquals(Color(0xFF789922), palette.bodyQuote, theme)
            assertEquals(Color(0xFFCC1105), palette.bodyDropSoon, theme)
            assertEquals(Color(0xFF0000F0), palette.bodyIp, theme)
            assertEquals(Color(0xFFCCCCCC), palette.bodyErased, theme)
            assertEquals(Color(0xFFE25E00), toshiakiSaidaneColor(palette, "そうだねx2", 3), theme)
            assertEquals(Color.Red, toshiakiSaidaneColor(palette, "そうだねx3", 3), theme)
        }

        val black = toshiakiPaletteFor("ブラック")
        assertEquals(Color(0xFFFC1105), black.headerSubject)
        assertEquals(Color(0xFF007551), black.headerAuthor)
        assertEquals(Color(0xFF008CE6), black.headerEmail)
        assertEquals(Color(0xFF008CE6), black.headerSelfPost)
        assertEquals(Color(0xFFF48FB1), black.headerSelfQuote)
        assertEquals(Color(0xFF11A743), black.headerQuoteAdd)
        assertEquals(Color(0xFFBEBEBE), black.headerSubtext)
        assertEquals(Color(0xFF009688), black.bodyLink)
        assertEquals(Color(0xFFF99A00), toshiakiSaidaneColor(black, "そうだねx2", 3))
        assertEquals(Color.Red, toshiakiSaidaneColor(black, "そうだねx3", 3))
    }
}
