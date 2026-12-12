package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import com.valoser.futacha.shared.state.shareddata.SHARED_BOARDS_RECORD_KEY
import com.valoser.futacha.shared.state.shareddata.SharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.decodeSharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.encodeSharedBoardsRecord
import com.valoser.futacha.shared.state.shareddata.withSharedBoardsRestore

/**
 * Audit 2026-12-08 G06: after a restore, lifting the restored boards' tombstones failed once and was only logged; the
 * board pass held during the restore then ran with the tombstone still there and could delete the restored board. The
 * lift is now tried a second time.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SharedBoardsRestoreTombstoneRetryTest {
    @Test
    fun aLiftThatFailsOnceIsTriedAgain() = runBlocking {
        val root = Files.createTempDirectory("futacha-restore-tombstone").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            val url = "https://may.2chan.net/b/"
            val key = compatBoardKey(url)
            store.upsertBoard(ClassicBoard(key, "may/b", url, url, 0))
            store.saveSharedData(
                mapOf(SHARED_BOARDS_RECORD_KEY to encodeSharedBoardsRecord(SharedBoardsRecord(tombstones = mapOf(key to 1L))))
            )
            var failuresLeft = 1
            val compat = object : ClassicStore by store {
                override suspend fun saveSharedData(values: Map<String, String?>) {
                    if (failuresLeft > 0) {
                        failuresLeft--
                        throw IOException("disk busy")
                    }
                    store.saveSharedData(values)
                }
            }

            val result = withSharedBoardsRestore(compat, null, keep = { true }) { "restored" }

            assertEquals("restored", result)
            val record = decodeSharedBoardsRecord(store.loadSharedData()[SHARED_BOARDS_RECORD_KEY])
            assertFalse(key in record.tombstones, "the restored board's tombstone stayed after one failed lift")
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }
}
