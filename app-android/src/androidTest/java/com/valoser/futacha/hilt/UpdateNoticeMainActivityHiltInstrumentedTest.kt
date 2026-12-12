package com.valoser.futacha.hilt

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.di.AimogeHttp
import com.valoser.futacha.di.AssetHttp
import com.valoser.futacha.di.NetworkModule
import com.valoser.futacha.di.NetworkServices
import com.valoser.futacha.di.OpenAiHttp
import com.valoser.futacha.shared.ai.sharedOpenAiHttp
import com.valoser.futacha.shared.download.sharedAssetDownloadHttp
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import com.valoser.futacha.shared.state.AppStateStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Phase 12, 12-3 (d): the update notice through MainActivity. The app's one root OkHttpClient is replaced by one
 * that answers GitHub's "latest release" with a newer version and refuses everything else, so nothing leaves the
 * device; MainActivity then builds its own VersionChecker from NetworkServices as it does in use, and the notice
 * appears and is offered once.
 *
 * On HiltTestApplication there is no FutachaApplication, so MainActivity takes its default ふたちゃ mode; the check
 * sits above the mode split in FutachaApp (one code path for all modes), which the JVM tests pin per mode.
 * UiAutomator only, no Compose test rule (it holds the screen's clock).
 */
@HiltAndroidTest
@UninstallModules(NetworkModule::class)
class UpdateNoticeMainActivityHiltInstrumentedTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var networkServices: NetworkServices
    @Inject lateinit var store: AppStateStore

    private val device: UiDevice get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var updateCheckWas: Boolean? = null

    @Module
    @InstallIn(SingletonComponent::class)
    object FakeNetworkModule {
        @Provides
        @Singleton
        fun rootOkHttpClient(): OkHttpClient = createRootOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request.url.toString()
                if (request.url.host != "api.github.com" || !request.url.encodedPath.endsWith("/releases/latest")) {
                    throw IOException("offline in this test: ${request.url.host}")
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(RELEASE_JSON.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        @Provides @Singleton @AimogeHttp
        fun aimogeHttp(): FutachaHttp = AimogeSharedClient.http()

        @Provides @Singleton @OpenAiHttp
        fun openAiHttp(): FutachaHttp = sharedOpenAiHttp()

        @Provides @Singleton @AssetHttp
        fun assetHttp(): FutachaHttp = sharedAssetDownloadHttp()
    }

    @Before fun setUp() {
        hiltRule.inject()
        requests.clear()
        context.getSharedPreferences(PROMPT_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking {
            updateCheckWas = store.isUpdateCheckEnabled.first()
            store.setUpdateCheckEnabled(true)
        }
        // FutachaApplication starts the network services, (12-S1) opens the user's database and (12-S6)
        // starts the board store's choice; on HiltTestApplication the test does all three, as the app would.
        networkServices.start(MutableStateFlow(1))
        com.valoser.futacha.shared.state.room.compat.CompatDatabases.start(context)
        store.startBoardStoreChoice()
    }

    @After fun restore() {
        device.pressHome()
        updateCheckWas?.let { runBlocking { store.setUpdateCheckEnabled(it) } }
        context.getSharedPreferences(PROMPT_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun theUpdateNoticeAppearsThroughMainActivityAndIsOfferedOnce() {
        startMainActivity()
        device.wait(Until.hasObject(By.text("アップデートのお知らせ")), 30_000) ||
            error("no update notice; requests: $requests; on screen: ${screenTexts()}")
        assertTrue(device.hasObject(By.textContains(LATEST)))
        assertTrue("asked GitHub: $requests", requests.any { it.endsWith("/repos/inqueuet/futacha/releases/latest") })
        // Shown: the release is remembered as offered (a week before it is offered again).
        assertEquals(
            LATEST,
            context.getSharedPreferences(PROMPT_PREFS, Context.MODE_PRIVATE).getString("offered_version", null)
        )
        device.findObject(By.text("OK"))?.click() ?: error("no OK on the notice; on screen: ${screenTexts()}")
        device.wait(Until.gone(By.text("アップデートのお知らせ")), 10_000) || error("the notice stayed")

        // A new MainActivity (the task cleared; the process is the test's and stays): its check gets the same
        // release from GitHub, but it is not offered a second time.
        device.pressHome()
        startMainActivity(clearTask = true)
        assertTrue(
            "offered twice; on screen: ${screenTexts()}",
            !device.wait(Until.hasObject(By.text("アップデートのお知らせ")), 8_000)
        )
    }

    private fun startMainActivity(clearTask: Boolean = false) {
        // NEW_TASK | RESET_TASK_IF_NEEDED as the launcher, or NEW_TASK | CLEAR_TASK for a new activity.
        // MainActivity is not exported (M66), so a shell `am start` is refused ("Permission Denial"); the test
        // runs in the app's process and starts it as the app's own task does.
        val flags = if (clearTask) 0x10008000 else 0x10200000
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setClassName(context.packageName, "com.valoser.futacha.MainActivity")
                .addFlags(flags)
        )
    }

    private fun screenTexts(): String {
        val dump = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString("UTF-8")
        return Regex("""(?:text|content-desc)="([^"]+)"""").findAll(dump).map { it.groupValues[1] }.toList().toString()
    }

    companion object {
        const val PROMPT_PREFS = "github_update_prompt"
        const val LATEST = "999.0.0"
        const val RELEASE_JSON = """{"tag_name":"v999.0.0","name":"futacha 999.0.0","body":"12-3 test release"}"""
        val requests = CopyOnWriteArrayList<String>()
    }
}
