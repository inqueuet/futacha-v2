package com.valoser.futacha

import org.junit.Assert.assertEquals
import android.provider.DocumentsContract
import android.net.Uri
import android.content.Intent
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.board.ScreenPreferencesState
import com.valoser.futacha.shared.ui.board.thread.ThreadScreen
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.createFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream

class MediaSaveResultInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fs = createFileSystem(context)
    private val root = "private/media_save_ui_${System.nanoTime()}"
    /** A colour of this run's own: a picture an earlier run left in the picked folder is not taken for this one's. */
    private val colour = android.graphics.Color.BLACK or (System.nanoTime().toInt() and 0xFFFFFF)
    private var loader: ImageLoader? = null
    private var client: FakeHttp? = null

    @After fun close() {
        rule.runOnUiThread { rule.activity.setContent {} }
        loader?.shutdown()
        client?.close()
        runBlocking { fs.deleteRecursively(root) }
        documentsGrant()?.let {
            context.contentResolver.releasePersistableUriPermission(
                it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    private fun openPreview(failSave: Boolean, requireFolder: Boolean = false) {
        val image = ByteArrayOutputStream().also {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
                eraseColor(colour)
                compress(Bitmap.CompressFormat.PNG, 100, it)
                recycle()
            }
        }.toByteArray()
        runBlocking { fs.writeBytes("$root/source.png", image).getOrThrow() }
        val source = fs.resolveAbsolutePath("$root/source.png")
        val mediaUrl = if (failSave) "https://save-test.invalid/failure.png" else source
        val page = ThreadPage("123", "保存テスト", null, null, listOf(
            Post("123", 0, null, null, "test", messageHtml = "保存結果の表示テスト", imageUrl = mediaUrl, thumbnailUrl = source)
        ))
        val repository = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getThread(board: String, threadId: String) = page
            override suspend fun getThreadByUrl(threadUrl: String) = page
            override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(page)
            override suspend fun getThreadContentByUrl(threadUrl: String) = ThreadPageContent(page)
        }
        val http = FakeHttp(HttpStack.OkHttp) { respond("missing", status = 404) }.also { client = it }
        val images = ImageLoader(context).also { loader = it }
        val destination = if (requireFolder) "Documents" else fs.resolveAbsolutePath("$root/export")
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalFutachaImageLoader provides images) {
                    MaterialTheme {
                        ThreadScreen(
                            board = BoardSummary("save-ui-test", "保存テスト", "test", "https://save-test.invalid/b/", ""),
                            history = emptyList(), threadId = "123", threadTitle = "保存テスト", initialReplyCount = 0,
                            repository = repository, httpClient = http?.http, fileSystem = fs,
                            preferencesState = ScreenPreferencesState("test", manualSaveDirectory = destination,
                                manualSaveLocation = SaveLocation.Path(destination), resolvedManualSaveDirectory = destination),
                            onBack = {}
                        )
                    }
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("添付画像").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("添付画像").performClick()
        rule.onNodeWithContentDescription("プレビューを閉じる").assertIsDisplayed()
        rule.onNodeWithText("保存", useUnmergedTree = true).performClick()
        // Since 2eb2491 an image save first asks where to (photos or file); these tests save to the file destination.
        rule.waitUntil(10_000) { rule.onAllNodesWithText("ファイルに保存").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("ファイルに保存").performClick()
    }

    @Test fun firstSaveSelectsFolderAndContinuesWithoutAnotherSaveTap() {
        openPreview(false, requireFolder = true)
        // Drive the real system picker through its accessibility tree, including its grant dialog.
        clickSystemText(android.os.Build.MODEL)
        clickSystemText("Documents")
        clickSystemText("USE THIS FOLDER", "このフォルダを使用")
        clickSystemText("ALLOW", "許可")
        rule.waitUntil(15_000) { rule.onAllNodesWithTag("media-save-notice").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("保存しました").assertIsDisplayed()
        rule.onNodeWithText("共有").assertIsDisplayed()
        rule.onNodeWithText("閉じる").performClick()
        // The picture itself is in the folder that was picked, whole.
        val picture = java.io.File(fs.resolveAbsolutePath("$root/source.png")).readBytes()
        val tree = requireNotNull(documentsGrant()) { "The picked folder's grant was not kept" }
        val saved = filesUnder(tree, DocumentsContract.getTreeDocumentId(tree)).filter { document ->
            context.contentResolver.openInputStream(document)?.use { it.readBytes() }?.contentEquals(picture) == true
        }
        saved.forEach { DocumentsContract.deleteDocument(context.contentResolver, it) }
        assertEquals(1, saved.size)
    }

    /** The app's kept grant of the folder this test picks. */
    private fun documentsGrant(): Uri? = context.contentResolver.persistedUriPermissions.map { it.uri }
        .firstOrNull { DocumentsContract.isTreeUri(it) && DocumentsContract.getTreeDocumentId(it) == "primary:Documents" }

    /** The PNG files of the picked folder, and of the folders under it. */
    private fun filesUnder(tree: Uri, folder: String): List<Uri> {
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
        val rows = requireNotNull(context.contentResolver.query(children, columns, null, null, null)).use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) to cursor.getString(1) else null }.toList()
        }
        return rows.flatMap { (id, type) ->
            when (type) {
                DocumentsContract.Document.MIME_TYPE_DIR -> filesUnder(tree, id)
                "image/png" -> listOf(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                else -> emptyList()
            }
        }
    }

    private fun clickSystemText(vararg labels: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            val node = labels.asSequence().flatMap { root?.findAccessibilityNodeInfosByText(it).orEmpty().asSequence() }
                .firstOrNull { it.text?.toString() in labels && it.isVisibleToUser }
            if (node != null) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").use { command ->
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(command).use { it.readBytes() }
                }
                android.os.SystemClock.sleep(300)
                return
            }
            android.os.SystemClock.sleep(100)
        }
        throw AssertionError("System picker control missing: ${labels.toList()}")
    }

    @Test fun localImageSaveLetsBrowsingContinueAndKeepsShareAboveThePreview() {
        openPreview(false)
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("media-save-notice").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("保存しました").assertIsDisplayed()
        val original = java.io.File(fs.resolveAbsolutePath("$root/source.png")).readBytes()
        org.junit.Assert.assertTrue(java.io.File(fs.resolveAbsolutePath("$root/export")).walkTopDown()
            .any { it.isFile && it.readBytes().contentEquals(original) })
        rule.onNodeWithText("共有").assertIsDisplayed()
        rule.onNodeWithContentDescription("プレビューを閉じる").performClick()
        rule.onNodeWithText("共有").assertIsDisplayed()
        rule.onNodeWithText("閉じる").performClick()
        rule.onNodeWithContentDescription("プレビューを閉じる").assertDoesNotExist()
    }

    @Test fun remoteFailureIsVisibleAboveThePreviewAndCanBeDismissed() {
        openPreview(true)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("保存結果").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("HTTP 404", substring = true).assertIsDisplayed()
        rule.onNodeWithText("閉じる").performClick()
        rule.onNodeWithContentDescription("プレビューを閉じる").assertIsDisplayed()
    }
}
