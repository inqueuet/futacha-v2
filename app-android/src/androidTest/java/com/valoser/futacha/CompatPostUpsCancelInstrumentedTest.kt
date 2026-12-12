@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader

import androidx.compose.runtime.CompositionLocalProvider

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.board.IncomingSharedAttachment
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.createFileSystem
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

/** L49: a cancelled あぷ小 pick leaves no あぷ小 mode behind, so a shared image is then attached as it is. */
class CompatPostUpsCancelInstrumentedTest {
    // The screen draws thumbnails through the app's image loader, which every host of it provides.
    private val testImageLoader by lazy {
        coil3.ImageLoader.Builder(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext).build()
    }
    @After fun shutDownTestImageLoader() = testImageLoader.shutdown()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val db = "l49-${System.nanoTime()}.db"
    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/849.htm"
    private val boardKey = compatBoardKey(boardUrl)
    private val board = ClassicBoard(boardKey, "L49", boardUrl, boardUrl, 0)
    private val tab = ClassicTab(compatTabKey(threadUrl), threadUrl, threadUrl, boardKey, "L49", "849", "L49",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
    private val client = FakeHttp(HttpStack.OkHttp) { respond("") }
    private lateinit var storage: AndroidCompatibilityStore
    private lateinit var fs: FileSystem

    @Before fun prepare() {
        storage = AndroidCompatibilityStore(rule.activity, databaseName = db)
        fs = createFileSystem(rule.activity)
        runBlocking {
            storage.initialize(); storage.upsertBoard(board); storage.openTab(tab)
            storage.saveToolbar(ClassicToolbarSurface.POST, classicToolbarMaster(ClassicToolbarSurface.POST).mapIndexed { index, item ->
                ClassicToolbarItem(item.key, index, item.defaultActive || item.key == "sio")
            })
        }
    }

    @After fun cleanup() {
        IncomingSharedAttachment.pending.value?.let(IncomingSharedAttachment::consume)
        rule.runOnUiThread { rule.activity.setContent {} }
        runBlocking { storage.closeForTest() }
        client.close()
        rule.activity.deleteDatabase(db)
    }

    @Test fun aSharedImageAfterACancelledUpsPickIsAttached() {
        rule.setContent { CompositionLocalProvider(LocalFutachaImageLoader provides testImageLoader) { ToshiakiProfileTheme("mono") {
            ToshiakiPostScreen(tab, board, FakeBoardRepository(), store = storage, preferences = emptyMap(), appVersion = "test",
                fileSystem = fs, httpClient = client?.http, onToolbarEdit = {}, onPostSent = {}, onBack = {})
        } } }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag("compat-post-toolbar-icon-sio", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("compat-post-toolbar-icon-sio", useUnmergedTree = true).performClick()
        // The system picker comes in front; it is left without choosing anything.
        rule.waitUntil(10_000) { !rule.activity.hasWindowFocus() }
        // Leave the picker with Back once it is in front. A fixed pause was not enough on a loaded emulator: a Back
        // sent while the picker was still starting was lost and focus never came back. Back is sent again (at most
        // a few times) only while the picker still holds the focus.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val ownPackage = rule.activity.packageName
        val pickerDeadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (device.currentPackageName == ownPackage && android.os.SystemClock.uptimeMillis() < pickerDeadline) Thread.sleep(100)
        device.waitForIdle(2_000)
        val backDeadline = android.os.SystemClock.uptimeMillis() + 20_000
        var backs = 0
        while (!rule.activity.hasWindowFocus() && backs < 4 && android.os.SystemClock.uptimeMillis() < backDeadline) {
            device.pressBack(); backs++
            val until = android.os.SystemClock.uptimeMillis() + 4_000
            while (!rule.activity.hasWindowFocus() && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(100)
        }
        rule.waitUntil(10_000) { rule.activity.hasWindowFocus() }
        rule.waitForIdle()

        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
        bitmap.recycle()
        IncomingSharedAttachment.offer(ImageData(png, "shared.png"))
        rule.waitUntil(5_000) { rule.onAllNodesWithText("共有された画像を添付").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("共有された画像を添付").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("compat-post-attachment-preview").fetchSemanticsNodes().isNotEmpty() }
    }
}
