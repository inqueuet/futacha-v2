package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.NoWebViewCookies
import com.valoser.futacha.shared.repository.RecordingWebViewCookies
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.RenameOutcome
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ptmt the person types says 「変更しました」 only once it is on the disk: the jar kept a refused cookie in memory, and
 * after a restart the old value (or none) was back.
 */
class ToshiakiPtmtCookieSaveTest {
    /** A disk that refuses every write while [broken]. */
    private class RefusingDisk(private val inner: InMemoryFileSystem = InMemoryFileSystem()) : FileSystem by inner {
        var broken = false
        private fun <T> refused(): Result<T> = Result.failure(java.io.IOException("disk full"))
        override suspend fun writeBytes(path: String, bytes: ByteArray) = if (broken) refused() else inner.writeBytes(path, bytes)
        override suspend fun appendBytes(path: String, bytes: ByteArray) = if (broken) refused() else inner.appendBytes(path, bytes)
        override suspend fun writeByteStream(path: String, block: suspend (FileWriteSink) -> Unit) =
            if (broken) refused() else inner.writeByteStream(path, block)
        override suspend fun writeString(path: String, content: String) = if (broken) refused() else inner.writeString(path, content)
        override suspend fun writeBytes(base: SaveLocation, relativePath: String, bytes: ByteArray) =
            if (broken) refused() else inner.writeBytes(base, relativePath, bytes)
        override suspend fun appendBytes(base: SaveLocation, relativePath: String, bytes: ByteArray) =
            if (broken) refused() else inner.appendBytes(base, relativePath, bytes)
        override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
            if (broken) refused() else inner.writeByteStream(base, relativePath, block)
        override suspend fun writeString(base: SaveLocation, relativePath: String, content: String) =
            if (broken) refused() else inner.writeString(base, relativePath, content)
        override suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String) =
            if (broken) refused() else inner.replaceAtomically(base, fromRelative, toRelative)
        override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> =
            if (broken) refused() else inner.renameIfAbsent(base, fromRelative, toRelative)
        override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
            if (broken) refused<Boolean>() else inner.writeIntoNewFile(base, relativePath, block)
    }

    @Test
    fun aPtmtThatDoesNotReachTheDiskIsAFailureAndOneThatDoesStaysAfterARestart() = runBlocking {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val disk = RefusingDisk()
        val repository = CookieRepository(PersistentCookieStorage(disk), NoWebViewCookies)
        saveCompatPtmtCookie(repository, "before", nowMillis = now)
        disk.broken = true
        val refused = runCatching { saveCompatPtmtCookie(repository, "after", nowMillis = now) }
        assertTrue(refused.isFailure, "the editor must hear that the value is not kept")
        disk.broken = false
        val restarted = CookieRepository(PersistentCookieStorage(disk), NoWebViewCookies)
        assertEquals(listOf("before"), restarted.listCookies().filter { it.name == "ptmt" }.map { it.value })
        // Once the disk takes it again, the value asked for is kept.
        saveCompatPtmtCookie(repository, "after", nowMillis = now)
        assertEquals(listOf("after"), CookieRepository(PersistentCookieStorage(disk), NoWebViewCookies).listCookies()
            .filter { it.name == "ptmt" }.map { it.value })
    }

    /** One kept for a single host went on being sent beside the new one. */
    @Test
    fun aChangedPtmtIsTheOnlyOneEveryHostIsSent() = runBlocking {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val hosts = listOf("2chan.net", "www.2chan.net", "may.2chan.net", "img.2chan.net")
        for (held in 0 until (1 shl hosts.size)) for (value in listOf("new", "")) {
            val disk = RefusingDisk()
            val repository = CookieRepository(PersistentCookieStorage(disk), RecordingWebViewCookies())
            val before = hosts.filterIndexed { index, _ -> held and (1 shl index) != 0 }
            before.forEach { host ->
                repository.setCookieAsAsked("https://${if (host == "2chan.net") "www.2chan.net" else host}/", "ptmt", "old-$host", host, expiresAtMillis = now + 100_000)
            }
            assertEquals(before.size, ptmtCookies(repository).size)
            val notice = changeCompatPtmt(repository, value, now)
            assertEquals(if (value.isBlank()) "削除しました" else "変更しました", notice)
            val restarted = CookieRepository(PersistentCookieStorage(disk), RecordingWebViewCookies())
            assertEquals(if (value.isBlank()) emptyList() else listOf("2chan.net" to "new"), ptmtCookies(restarted).map { it.domain.trimStart('.') to it.value }, "$before -> $value")
            if (value.isNotBlank()) assertEquals("変更はありません", changeCompatPtmt(repository, value, now))
        }
    }

    /** A new value the disk refuses leaves the ones that were sent. */
    @Test
    fun aRefusedChangeKeepsTheEarlierOnes() = runBlocking {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val disk = RefusingDisk()
        val repository = CookieRepository(PersistentCookieStorage(disk), RecordingWebViewCookies())
        repository.setCookieAsAsked("https://may.2chan.net/", "ptmt", "old", "may.2chan.net", expiresAtMillis = now + 100_000)
        disk.broken = true
        assertTrue(runCatching { changeCompatPtmt(repository, "new", now) }.isFailure)
        disk.broken = false
        assertEquals(listOf("old"), ptmtCookies(CookieRepository(PersistentCookieStorage(disk), RecordingWebViewCookies())).map { it.value })
    }
}
