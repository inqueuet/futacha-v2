package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import coil3.ImageLoader
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.ftutter.FtutterBrightness
import com.valoser.futacha.shared.ui.ftutter.FtutterCatalogHolder
import com.valoser.futacha.shared.ui.ftutter.FtutterCatalogPictureNg
import com.valoser.futacha.shared.ui.ftutter.FtutterCatalogScreen
import com.valoser.futacha.shared.ui.ftutter.FtutterTheme
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** ふたったー風's catalog: 「画像NGに登録」 is in the long press only while the extension is on, and a rule hides the thread. */
class FtutterCatalogPictureNgInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val board = BoardSummary("picture-img", "img", "", "https://img.2chan.net/b/", "")
    private val holder = FtutterCatalogHolder()
    private var pictureNg by mutableStateOf<FtutterCatalogPictureNg?>(null)
    private val asked = mutableListOf<String>()
    private lateinit var images: ImageLoader
    private val repository = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            CatalogPageContent(listOf("1", "2").map { id ->
                CatalogItem(id = id, title = "題$id", thumbnailUrl = "https://example.invalid/cat/$id.jpg", fullImageUrl = null,
                    threadUrl = "${board}res/$id.htm", replyCount = 1)
            })
    }

    @After fun cleanup() { rule.runOnUiThread { rule.activity.setContent {} }; if (::images.isInitialized) images.shutdown() }

    private fun ng(vararg rules: ClassicNgRule) =
        FtutterCatalogPictureNg.of(board.url, "img-b", rules.toList(), null, null, null) { asked += it.id }

    private fun shown(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    @Test fun thePictureIsRegisteredFromTheLongPressAndItsThreadLeavesTheCatalog() {
        images = ImageLoader.Builder(rule.activity).build()
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides images, LocalFutachaCatalogImageLoader provides images) {
                MaterialTheme { FtutterTheme(null, FtutterBrightness.LIGHT) {
                    FtutterCatalogScreen(board, listOf(board), repository, emptyList(), mapOf(FtutterKeys.USE_ZOOM to "false"), holder,
                        { _, _ -> }, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, pictureNg = pictureNg)
                } }
            }
        }
        rule.waitUntil(10_000) { shown("ftutter-catalog-item") == 2 }
        rule.onAllNodesWithTag("ftutter-catalog-item")[0].performTouchInput { longClick() }
        rule.waitUntil(5_000) { shown("ftutter-thumb-dialog") == 1 }
        assertEquals("the extension is off", 0, shown("ftutter-thumb-NG_PICTURE"))
        rule.runOnUiThread { pictureNg = ng() }
        rule.waitUntil(5_000) { shown("ftutter-thumb-NG_PICTURE") == 1 }
        rule.onNodeWithTag("ftutter-thumb-NG_PICTURE").assertIsEnabled().performClick()
        rule.waitUntil(5_000) { asked == listOf("1") && shown("ftutter-thumb-dialog") == 0 }
        val same = ClassicNgRule("same", ClassicNgKind.CATALOG_IMAGE, "img-b", "https://example.invalid/cat/1.jpg", 1)
        rule.runOnUiThread { pictureNg = ng(same) }
        rule.waitUntil(5_000) { shown("ftutter-catalog-item") == 1 }
        assertEquals(listOf("1"), holder.ngRemoved.map { it.id })
        assertEquals("画像NG", holder.ngReasons.values.single())
    }
}
