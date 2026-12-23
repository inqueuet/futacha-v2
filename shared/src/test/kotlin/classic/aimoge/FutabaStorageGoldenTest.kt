package com.valoser.futacha.shared.classic.aimoge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the app writes for Futaba-only data ([FutabaOnlyEncodings]), byte for byte: the store's rows and the files. */
@RunWith(RobolectricTestRunner::class)
class FutabaStorageGoldenTest {
    private val golden: Map<String, String> = linkedMapOf(
        "backup" to "{\"schemaVersion\":1,\"exportedAtEpochMillis\":5000,\"boards\":[{\"key\":\"compat_board_093561aba2d78ad8\",\"name\":\"虹裏may\",\"canonicalUrl\":\"https://may.2chan.net/b/\",\"originalUrl\":\"https://may.2chan.net/b/futaba.php\",\"sortOrder\":0}],\"tabs\":[{\"key\":\"compat_tab_198a20e9a8b73254\",\"canonicalUrl\":\"https://may.2chan.net/b/res/1439323740.htm\",\"originalUrl\":\"https://may.2chan.net/b/res/1439323740.htm\",\"boardKey\":\"compat_board_093561aba2d78ad8\",\"boardName\":\"虹裏may\",\"threadNo\":\"1439323740\",\"title\":\"スレ\",\"thumbnailUrl\":\"https://may.2chan.net/b/thumb/1s.jpg\",\"replyCount\":12,\"checkedReplyCount\":3,\"isDead\":false,\"isDeleted\":false,\"isIsolated\":false,\"isExploded\":false,\"isOld\":false,\"favorite\":true,\"insertedAtEpochMillis\":1000,\"contentUpdatedAtEpochMillis\":2000,\"scrollAnchor\":{\"postNo\":\"1439323745\",\"offsetPx\":12,\"fallbackIndex\":4,\"snapshotRevision\":7},\"snapshotRevision\":7,\"refreshOnActivation\":false}],\"history\":[{\"canonicalUrl\":\"https://may.2chan.net/b/res/1439323740.htm\",\"originalUrl\":\"https://may.2chan.net/b/res/1439323740.htm\",\"boardKey\":\"compat_board_093561aba2d78ad8\",\"boardName\":\"虹裏may\",\"threadNo\":\"1439323740\",\"title\":\"スレ\",\"thumbnailUrl\":null,\"replyCount\":12,\"contentUpdatedAtEpochMillis\":2000,\"scrollAnchor\":{\"postNo\":null,\"offsetPx\":0,\"fallbackIndex\":0,\"snapshotRevision\":0},\"lastVisitedEpochMillis\":3000}],\"catalogPreferences\":[{\"boardKey\":\"compat_board_093561aba2d78ad8\",\"sort\":\"CATALOG\",\"layout\":\"GRID\",\"replyPriorityEnabled\":true,\"showNonPriority\":true,\"fewRepliesDelay\":0}],\"preferences\":{\"compat.thread.threadFontSize\":\"18\"},\"ngRules\":[{\"id\":\"ng1\",\"kind\":\"CATALOG_WORD\",\"scopeKey\":\"compat_board_093561aba2d78ad8\",\"normalizedValue\":\"word\",\"createdAtEpochMillis\":4000,\"imageUrl\":null,\"memo\":\"\",\"isRegex\":false}],\"workspace\":{\"activeTabKey\":\"compat_tab_198a20e9a8b73254\",\"catalogHostBoardKey\":null,\"mainSelectorOpen\":false,\"catalogSelectorOpen\":false,\"threadSelectorOpen\":false,\"selectorPresentation\":\"ABOVE\",\"generation\":0},\"toolbars\":[],\"tabViews\":[{\"tabKey\":\"compat_tab_198a20e9a8b73254\",\"profile\":\"futaber\",\"ordinal\":0,\"addedAtEpochMillis\":1000}]}",
        "metadata" to "{\"threadId\":\"1439323740\",\"boardId\":\"may-b\",\"boardName\":\"虹裏may\",\"boardUrl\":\"https://may.2chan.net/b/\",\"title\":\"スレ\",\"savedAt\":6000,\"expiresAtLabel\":null,\"posts\":[{\"id\":\"1439323740\",\"order\":0,\"author\":null,\"subject\":null,\"timestamp\":\"26/11/10(月)11:59:00\",\"messageHtml\":\"本文\",\"originalImageUrl\":\"https://may.2chan.net/b/src/1.jpg\",\"localImagePath\":\"images/1.jpg\",\"originalVideoUrl\":null,\"localVideoPath\":null,\"originalThumbnailUrl\":\"https://may.2chan.net/b/thumb/1s.jpg\",\"localThumbnailPath\":\"thumbs/1s.jpg\"}],\"totalSize\":99}",
        "savedMetadata" to "{\"threadId\":\"1439323740\",\"boardId\":\"may-b\",\"boardName\":\"虹裏may\",\"boardUrl\":\"https://may.2chan.net/b/\",\"title\":\"スレ\",\"storageId\":\"may-b__1439323740_c3abacf1_s0_0\",\"savedAt\":0,\"expiresAtLabel\":null,\"posts\":[{\"id\":\"1439323740\",\"order\":null,\"author\":\"としあき\",\"subject\":null,\"timestamp\":\"26/11/10(月)11:59:00\",\"messageHtml\":\"本文\",\"originalImageUrl\":null,\"localImagePath\":null,\"originalVideoUrl\":null,\"localVideoPath\":null,\"originalThumbnailUrl\":null,\"localThumbnailPath\":null}],\"totalSize\":0,\"strippedExternalResources\":true,\"mediaOutcome\":{\"imageCount\":0,\"videoCount\":0,\"downloadFailureCount\":0,\"skippedMediaCount\":0,\"totalMediaCount\":0,\"goneFailureCount\":0},\"contentFingerprint\":\"50a12e1430e72be3\"}",
    )
    private val goldenRows: Map<String, String> = linkedMapOf(
        "compat_board" to "board_key=compat_board_093561aba2d78ad8|name=虹裏may|canonical_url=https://may.2chan.net/b/|original_url=https://may.2chan.net/b/futaba.php|sort_order=0|compat_listed=1|app_position=null|app_id=null|app_name=null|app_url=null|app_category=|app_description=|app_pinned=0",
        "compat_tab" to "tab_key=compat_tab_198a20e9a8b73254|canonical_url=https://may.2chan.net/b/res/1439323740.htm|original_url=https://may.2chan.net/b/res/1439323740.htm|board_key=compat_board_093561aba2d78ad8|board_name=虹裏may|thread_no=1439323740|title=スレ|thumbnail_url=https://may.2chan.net/b/thumb/1s.jpg|reply_count=2|checked_reply_count=3|is_dead=0|is_isolated=0|is_exploded=0|is_old=0|favorite=1|inserted_at=1000|content_updated_at=2000|scroll_anchor_json={\"postNo\":\"1439323745\",\"offsetPx\":12,\"fallbackIndex\":4,\"snapshotRevision\":7}|snapshot_revision=7|is_deleted=0|refresh_on_activation=0",
        "history_entry" to "identity=compat::https://may.2chan.net/b/res/1439323740.htm|sort_key=0|thread_id=1439323740|board_id=compat_board_093561aba2d78ad8|board_url=|board_name=|title=|title_image_url=|last_visited_at=0|reply_count=0|last_read_item_index=0|last_read_item_offset=0|last_read_post_id=null|has_auto_save=0|auto_refresh_disabled=0|last_confirmed_alive_at=null|has_self_post=0|last_self_post_at=null|thread_status=null|viewed_post_count=null|viewed_last_post_id=null|viewed_at=null|canonical_thread_url=null|in_app=0|in_compat=1|compat_url=https://may.2chan.net/b/res/1439323740.htm|compat_original_url=https://may.2chan.net/b/res/1439323740.htm|compat_board_key=compat_board_093561aba2d78ad8|compat_board_name=虹裏may|compat_thread_no=1439323740|compat_title=スレ|compat_thumbnail_url=null|compat_reply_count=12|compat_content_updated_at=2000|compat_last_visited_at=3000|compat_orphan=null",
        "history_position" to "identity=compat::https://may.2chan.net/b/res/1439323740.htm|mode=toshiaki|payload={}",
        "compat_thread_snapshot" to "tab_key=compat_tab_198a20e9a8b73254|revision=7|fetched_at=2000|board_title=二次元裏|expires_label=19:54頃消えます|deleted_notice=null|byte_count=679",
        "compat_post" to "tab_key=compat_tab_198a20e9a8b73254|revision=7|position=0|post_json={\"position\":0,\"postNo\":\"1439323740\",\"timestamp\":\"26/11/10(月)11:59:00\",\"messageHtml\":\"本文\"}\ntab_key=compat_tab_198a20e9a8b73254|revision=7|position=1|post_json={\"position\":1,\"postNo\":\"1439323741\",\"author\":\"としあき\",\"mail\":\"sage\",\"timestamp\":\"26/11/10(月)12:00:00\",\"posterId\":\"ID:abcd\",\"messageHtml\":\"&gt;&gt;1439323740\",\"imageUrl\":\"https://may.2chan.net/b/src/1.jpg\",\"thumbnailUrl\":\"https://may.2chan.net/b/thumb/1s.jpg\",\"saidaneLabel\":\"そうだねx2\",\"referencedCount\":1,\"thumbnailWidth\":250,\"thumbnailHeight\":188,\"imageFileSizeBytes\":12345,\"quoteReferences\":[{\"text\":\">>1439323740\",\"targetPostIds\":[\"1439323740\"]}],\"quoteReferencesParsed\":true}",
    )

    @Test
    fun futabaOnlyDataIsWrittenByteForByteAsBefore() {
        val root = Files.createTempDirectory("futacha-storage-golden").toFile()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(DATABASE)
        // The history on the rows it shares with ふたちゃ's, as the app has it once an older list was taken over.
        val store = AndroidCompatibilityStore(context, JvmFileSystem(root), DATABASE, currentTimeMillis = { 7_000L })
            .also { it.takeHistoryAsOnTableForTest() }
        val actual = try {
            runBlocking { FutabaOnlyEncodings.files(InMemoryFileSystem()) + FutabaOnlyEncodings.storeRows(store) }
        } finally {
            store.close()
            context.deleteDatabase(DATABASE)
            root.deleteRecursively()
        }
        val expected = golden + goldenRows
        assertEquals(expected.keys, actual.keys)
        assertEquals(emptyList(), expected.filter { (name, text) -> actual.getValue(name) != text }.keys.map { "$it: ${actual.getValue(it)}" })
    }

    /** The backup file of today restores to the same records. */
    @Test
    fun aFutabaOnlyBackupRestoresTheSameRecords() {
        assertEquals(FutabaOnlyEncodings.backup, decodeCompatSettingsBackup(golden.getValue("backup")))
    }
}

private const val DATABASE = "futaba-storage-golden.db"
