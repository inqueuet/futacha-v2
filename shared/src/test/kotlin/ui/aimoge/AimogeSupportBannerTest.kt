package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.valoser.futacha.shared.network.aimoge.AimogeAuth
import com.valoser.futacha.shared.network.aimoge.AimogeAuthApi
import com.valoser.futacha.shared.network.aimoge.AimogeSecretStorage
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.aimoge.parseAimogeSupportBanner
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The site's supporter banner is an advertisement: nothing is shown and nothing is asked for until the person turns it on. */
@RunWith(RobolectricTestRunner::class)
class AimogeSupportBannerTest {
    @get:Rule val compose = createComposeRule()

    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var status = 200
    private val on = mutableStateOf(false)
    private val address = mutableStateOf("https://nijiurachan.net/b/aimg/")
    private val unlocked = mutableStateOf(true)

    private fun answer(
        category: String = "safe", own: String = "safe", image: String = "https://ads.nijiurachan.net/i/1.png",
        click: String? = "https://nijiurachan.net/support", size: String = """"image_width":468,"image_height":60,"""
    ) = """{"category":"$category","ads":[{"id":"1","kind":"regular","category":"$own","title":"支援","body":"","image_url":"$image",$size"image_alt":"支援のお願い","click_url":${click?.let { "\"$it\"" }}}]}"""

    @BeforeTest fun start() {
        AimogeAvailability.sitesEnabled = true
        AimogeSharedClient.resetForTest {
            FakeHttp(HttpStack.OkHttp) { request -> asked += request.url.toString(); respond(if (status == 200) answer() else "", status) }.http
        }
    }

    @AfterTest fun end() { AimogeAvailability.sitesEnabled = false; AimogeSharedClient.resetForTest() }

    private fun show() {
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { WithTestLastingWork { MaterialTheme {
            CompositionLocalProvider(LocalAimogeSupportBannerOn provides on, LocalFutachaImageLoader provides loader, LocalFutachaAppUnlocked provides unlocked.value) {
                AimogeSupportBannerBar(address.value)
            }
        } } }
    }

    private fun banners() = compose.onAllNodesWithTag("aimoge-support-banner")
    private fun waitForPicture() = compose.waitUntil(10_000) { compose.onAllNodesWithTag("aimoge-support-banner-picture").fetchSemanticsNodes().isNotEmpty() }

    @Test fun nothingIsShownOrAskedForUntilItIsTurnedOn() {
        assertEquals(false, aimogeSupportBannerOn(emptyMap()))
        assertEquals(false, aimogeSupportBannerOn(mapOf(AIMOGE_SUPPORT_BANNER_STORAGE_KEY to "OFF")))
        assertEquals(true, aimogeSupportBannerOn(mapOf(AIMOGE_SUPPORT_BANNER_STORAGE_KEY to "ON")))
        show()
        compose.waitForIdle()
        banners().assertCountEquals(0)
        assertEquals(emptyList(), asked.toList())
        on.value = true
        waitForPicture()
        assertEquals(1, asked.size)
        assertTrue("category=safe" in asked.single(), asked.single())
        compose.onNodeWithTag("aimoge-support-banner-picture").assertHasClickAction()
        on.value = false
        compose.waitForIdle()
        banners().assertCountEquals(0)
        assertEquals(1, asked.size)
    }

    @Test fun onlyAimogeHasItAndNotUnderTheLock() {
        on.value = true; unlocked.value = false
        show()
        // Turned on and an あいもげ board, but locked: a while of real time goes by with nothing asked and nothing shown.
        val _ = runCatching { compose.waitUntil(1_500) { asked.isNotEmpty() } }
        banners().assertCountEquals(0)
        assertEquals(emptyList(), asked.toList(), "asked under the lock")
        address.value = "https://may.2chan.net/b/futaba.php"; unlocked.value = true
        compose.waitForIdle()
        banners().assertCountEquals(0)
        assertEquals(emptyList(), asked.toList())
    }

    @Test fun noBannerNowLeavesNoEmptyPlace() {
        on.value = true; status = 204
        show()
        compose.waitUntil(10_000) { asked.isNotEmpty() && banners().fetchSemanticsNodes().isEmpty() }
    }

    @Test fun onlyWhatMayBeShownIsTaken() {
        val banner = checkNotNull(parseAimogeSupportBanner(answer()))
        assertEquals("https://nijiurachan.net/support", banner.clickUrl)
        assertEquals("支援のお願い", banner.label)
        assertNull(parseAimogeSupportBanner(answer(own = "r18")), "a banner for adults")
        assertNull(parseAimogeSupportBanner(answer(category = "r18")), "an answer of the other kind")
        assertNull(parseAimogeSupportBanner(answer(image = "http://ads.nijiurachan.net/i/1.png")), "a picture without https")
        assertNull(parseAimogeSupportBanner("""{"category":"safe","ads":[]}"""))
        assertEquals("https://ads.nijiurachan.net/i/2.png", parseAimogeSupportBanner(answer(image = "/i/2.png"))?.imageUrl)
        for (elsewhere in listOf("https://example.com/", "http://nijiurachan.net/", "https://evilnijiurachan.net/", "https://nijiurachan.net:8443/",
            "https://a@nijiurachan.net/", "javascript:alert(1)", null)) {
            assertNull(checkNotNull(parseAimogeSupportBanner(answer(click = elsewhere))).clickUrl, "leads to $elsewhere")
        }
        for (size in listOf("", """"image_width":0,"image_height":60,""", """"image_width":468,"image_height":99999,""")) {
            assertEquals(468 to 60, checkNotNull(parseAimogeSupportBanner(answer(size = size))).let { it.width to it.height })
        }
    }

    @Test fun theSettingIsOffAtFirstAndSavedAsItIsChosen() {
        val saved = CopyOnWriteArrayList<Boolean>()
        val now = mutableStateOf(false)
        val auth = AimogeAuth(object : AimogeSecretStorage { override fun read(): String? = null; override fun write(value: String) = Unit },
            AimogeAuthApi(AimogeSharedClient.http()), persistPending = true)
        compose.setContent { WithTestLastingWork { MaterialTheme {
            AimogeSettingsContent(auth, "aimg", onDismiss = {}, supportBanner = AimogeBannerSetting(now.value) { saved += it; now.value = it })
        } } }
        compose.onNodeWithTag("aimoge-settings-banner").performScrollTo().assertIsOff().performClick()
        compose.waitUntil(5_000) { saved.toList() == listOf(true) }
        compose.onNodeWithTag("aimoge-settings-banner").assertIsOn()
    }

    /** Read from the sources: the catalog and the thread of each of the four modes have the banner's place. */
    @Test fun everyModeHasItsPlace() {
        for (screen in listOf("board/catalog/CatalogScreenHostComponents", "board/thread/ThreadScreenScaffoldHost", "toshiaki/ToshiakiCatalogScaffold",
            "toshiaki/ToshiakiThreadScaffold", "futaber/FutaberCatalog", "futaber/FutaberThreadParts", "ftutter/FtutterCatalog", "ftutter/FtutterThreadParts")) {
            assertEquals(1, Regex("""\bAimogeSupportBannerBar\(""").findAll(File("src/main/kotlin/ui/$screen.kt").readText()).count(), screen)
        }
    }
}
