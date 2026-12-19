package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The old toshiaki's keyword.cfg and setting.cfg are restored each on its own: a damaged one is named in the result and
 * the other restored (a damaged one used to stop both). When neither reads, the restore fails as before.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class LegacyBackupDamagedFileTest {
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private fun encoded(json: String) = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())

    /**
     * A whole restore of words whose board cannot be read or is kept for one board: the store holds none of them on
     * every board, and the result tells how many were left out and why.
     */
    @Test
    fun wordsLeftOutForTheirBoardAreToldAndNotStoredOnEveryBoard() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-legacy-scope").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val files = InMemoryFileSystem()
            val location = SaveLocation.Path("/backup")
            files.writeString(
                location, "keyword.cfg",
                encoded(
                    """{"strFileType":"keyword",
                      "arrCatalogIgnoreList":[["???","a"],["allboard","c"]],
                      "arrCatalogExtractList":[["","e"]],
                      "arrThreadIgnoreOnlyList":[["d","https%3A%2F%2Fmay.2chan.net%2Fb%2F"]]}"""
                )
            ).getOrThrow()
            val summary = importCompatLegacyBackup(store, files, location, emptyList())
            assertTrue("入れなかった物：板が読めない物2件、1 つの板だけのスレNG1件" in summary, summary)
            val stored = store.ngRules.first()
            assertEquals(listOf("c" to "*"), stored.map { it.normalizedValue to it.scopeKey })
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aDamagedFileDoesNotStopTheOther() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-legacy-backup").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val files = InMemoryFileSystem()
            val location = SaveLocation.Path("/backup")
            files.writeString(location, "keyword.cfg", "これはBase64ではない!!").getOrThrow()
            files.writeString(location, "setting.cfg", encoded("""{"strFileType":"setting","controlCatalogVolumeKey":"screen"}""")).getOrThrow()

            val summary = importCompatLegacyBackup(store, files, location, emptyList())
            assertTrue("keyword.cfg は壊れていて読めませんでした" in summary, summary)

            files.writeString(location, "setting.cfg", encoded("""["not an object"]""")).getOrThrow()
            assertFailsWith<Throwable> { importCompatLegacyBackup(store, files, location, emptyList()) }
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aFileThatCannotBeReadIsToldNotTakenAsMissing() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-legacy-unreadable").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val files = InMemoryFileSystem()
            val location = SaveLocation.Path("/backup")
            files.writeString(location, "keyword.cfg", "A".repeat(com.valoser.futacha.shared.classic.MAX_COMPAT_LEGACY_BACKUP_BYTES + 1)).getOrThrow()
            files.writeString(location, "setting.cfg", encoded("""{"strFileType":"setting","controlCatalogVolumeKey":"screen"}""")).getOrThrow()

            val summary = importCompatLegacyBackup(store, files, location, emptyList())
            assertTrue("keyword.cfg は大きすぎるか読み込みに失敗したため読めませんでした" in summary, summary)

            // Only a file that is not there at all is passed over without a word.
            files.delete(location, "keyword.cfg").getOrThrow()
            val alone = importCompatLegacyBackup(store, files, location, emptyList())
            assertTrue("keyword.cfg" !in alone, alone)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** A location that does not tell the size is read in pieces and stopped one byte past the limit, not read whole. */
    @Test
    fun anUntoldSizeStopsAtTheLimit() = runBlocking<Unit> {
        val location = SaveLocation.Path("/backup")
        var handed = 0L
        val files = object : com.valoser.futacha.shared.util.FileSystem by InMemoryFileSystem() {
            override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long = -1L
            override suspend fun <T> readByteStream(
                base: SaveLocation,
                relativePath: String,
                block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T
            ): Result<T> = runCatching {
                block(object : com.valoser.futacha.shared.util.FileReadSource {
                    override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        java.util.Arrays.fill(bytes, offset, offset + length, 'A'.code.toByte())
                        handed += length
                        return length
                    }
                })
            }
        }
        assertFailsWith<IllegalArgumentException> { files.readCompatBackupTextWithLimit(location, "keyword.cfg", 100_000) }
        assertTrue(handed <= 100_000 + 1, "read $handed bytes")
    }

    /** A source that keeps giving nothing is given up on instead of being read forever; a few empty reads are waited through. */
    @Test
    fun aReadThatGivesNothingIsGivenUpOn() = runBlocking<Unit> {
        val location = SaveLocation.Path("/backup")
        fun files(emptyReads: Int) = object : com.valoser.futacha.shared.util.FileSystem by InMemoryFileSystem() {
            var calls = 0
            var given = false
            override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long = -1L
            override suspend fun <T> readByteStream(
                base: SaveLocation,
                relativePath: String,
                block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T
            ): Result<T> = runCatching {
                block(object : com.valoser.futacha.shared.util.FileReadSource {
                    override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        calls++
                        // A reader that never gives up would spin here for ever: stop it so the test fails instead.
                        if (calls > 10_000) throw AssertionError("still reading after $calls empty reads")
                        if (calls <= emptyReads) return 0
                        if (given) return -1
                        given = true
                        bytes[offset] = 'A'.code.toByte()
                        return 1
                    }
                })
            }
        }
        assertEquals("A", files(3).readCompatBackupTextWithLimit(location, "keyword.cfg", 100))
        val stuck = files(Int.MAX_VALUE)
        assertFailsWith<java.io.IOException> { stuck.readCompatBackupTextWithLimit(location, "keyword.cfg", 100) }
        assertTrue(stuck.calls <= com.valoser.futacha.shared.util.MAX_EMPTY_READS, "read ${stuck.calls} times")
    }
}
