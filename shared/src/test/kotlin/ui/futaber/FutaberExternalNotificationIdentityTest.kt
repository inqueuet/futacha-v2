package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.ui.toshiaki.PatrolDeleteOutcome
import com.valoser.futacha.shared.ui.toshiaki.PatrolResults
import com.valoser.futacha.shared.ui.toshiaki.ShownPatrolResult
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiExternalWatcher
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiExternalWatcherEntry
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiExternalWatcherSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

/** Exercises the production load/remove boundary; the fake only implements the provider's opaque-key storage. */
@OptIn(ExperimentalCoroutinesApi::class)
class FutaberExternalNotificationIdentityTest {
    private fun entry(key: String?, keyword: String = "猫", url: String = "https://may.2chan.net/b/res/1234.htm") =
        ToshiakiExternalWatcherEntry(key ?: url, true, "共通通知", 12, url,
            extractedKeyword = keyword, boardName = "may", insertedAtEpochMillis = 100, updatedAtEpochMillis = 200,
            shown = key?.let(ShownPatrolResult::InNijilog))

    private class Provider(entries: List<ToshiakiExternalWatcherEntry>) : ToshiakiExternalWatcher {
        var rows = entries
        val deleted = mutableListOf<String>()
        var failDelete = false
        override fun observe() = flow { emit(Result.success(ToshiakiExternalWatcherSnapshot(true, true, entries = rows, fromNijilog = true))) }
        override suspend fun delete(shown: ShownPatrolResult) = deleteShown(listOf(shown))
        override suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome> {
            val keys = shown.map { (it as ShownPatrolResult.InNijilog).providerKey }
            deleted += keys
            if (failDelete) return Result.failure(IllegalStateException("削除失敗"))
            rows = rows.filterNot { (it.shown as? ShownPatrolResult.InNijilog)?.providerKey in keys }
            return Result.success(PatrolDeleteOutcome.Deleted)
        }
        override fun openManager() = Result.success(Unit)
    }

    private fun TestScope.shown(provider: Provider): FutaberExternalWatcher {
        // The deletes run on the test's own scheduler, so settle() waits for them too.
        val patrol = PatrolResults(provider, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        backgroundScope.launch { patrol.show() }
        return FutaberExternalWatcher(provider, patrol, this)
    }

    @Test fun differentKeywordsAtOneCanonicalUrlDeleteOnlyTheChosenProviderKey() = runTest {
        val provider = Provider(listOf(entry("first"), entry("second", "犬", "http://may.2chan.net/b/res/1234.htm?x=1"),
            entry("unrelated", url = "https://may.2chan.net/b/res/5678.htm")))
        val state = shown(provider)
        settle()
        val first = state.results!!.first()
        assertEquals(state.results!![1].history.canonicalUrl, first.history.canonicalUrl)
        assertEquals(listOf("猫", "犬", "猫"), state.results!!.map { it.keyword })
        state.remove(first)
        settle()
        assertEquals(listOf("first"), provider.deleted)
        assertEquals(listOf("second", "unrelated"), provider.rows.map { it.key })
        assertEquals(listOf("犬", "猫"), state.results!!.map { it.keyword })
    }

    @Test fun otherwiseIdenticalProviderRowsKeepTheirOwnIdentityAndDeletionKey() = runTest {
        val provider = Provider(listOf(entry("opaque:one"), entry("opaque:two")))
        val state = shown(provider)
        settle()
        val rows = state.results!!
        assertNotEquals(rows[0], rows[1], "Distinct provider IDs must survive conversion even if all visible fields match")
        state.remove(rows[0])
        settle()
        assertEquals(listOf("opaque:one"), provider.deleted)
        assertEquals(listOf("opaque:two"), provider.rows.map { it.key })
    }

    @Test fun providerKeyCannotBeReplacedByTheNormalizedUrlOrAStaleUrlMapping() = runTest {
        val provider = Provider(listOf(entry("opaque:first")))
        val state = shown(provider)
        settle()
        val old = state.results!!.single()
        provider.rows = listOf(entry("opaque:new", "犬"))
        state.reload()
        settle()
        state.remove(old)
        settle()
        assertEquals(listOf("opaque:first"), provider.deleted)
        assertEquals(listOf("opaque:new"), provider.rows.map { it.key })
    }

    /** The failure stays on the screen after the read that follows the delete (before, the read wrote over it). */
    @Test fun failedSingleDeletionKeepsEveryProviderRowAndReportsFailure() = runTest {
        val provider = Provider(listOf(entry("first"), entry("second", "犬"))).also { it.failDelete = true }
        val state = shown(provider)
        settle()
        state.remove(state.results!!.first())
        settle()
        assertEquals(listOf("first"), provider.deleted)
        assertEquals(2, provider.rows.size)
        assertEquals(2, state.results!!.size)
        assertEquals("削除失敗", state.status)
    }

    /** A row にじろぐ gave no key cannot be named: nothing is sent (before, its address stood in for the key). */
    @Test fun aRowWithoutAProviderKeyIsNotDeletedAndSaysSo() = runTest {
        val provider = Provider(listOf(entry(null), entry("second", "犬")))
        val state = shown(provider)
        settle()
        state.remove(state.results!!.first())
        settle()
        assertEquals(emptyList(), provider.deleted)
        assertEquals("削除対象を確認できませんでした", state.status)
        state.clear()
        settle()
        assertEquals(listOf("second"), provider.deleted)
        assertEquals(1, provider.rows.size)
    }

    @Test fun externalIdentityDoesNotAlterTheStoredInternalResultJson() {
        val result = assertNotNull(futaberWatchResultFromExternal(entry("provider-key-that-must-not-be-persisted")))
        val encoded = Json { encodeDefaults = true }.encodeToString(result)
        assertFalse(encoded.contains("provider-key-that-must-not-be-persisted"))
        assertFalse(encoded.contains("externalEntryKey"))
        assertTrue(encoded.contains("共通通知"))
    }
}

/** Runs what is due within five seconds of test time, the background holder's reads included (advanceUntilIdle does not
 * wait for background work, so it returned before the list was read). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun TestScope.settle() {
    advanceTimeBy(5_000)
    runCurrent()
}
