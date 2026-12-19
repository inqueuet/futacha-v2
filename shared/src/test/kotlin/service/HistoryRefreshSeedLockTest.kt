package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.IndexedAutoSave
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageLockKey

class HistoryRefreshSeedLockTest {
    private val complete = AutoSavePage(postCount = 1, isTruncated = false)

    private fun <T> SeededAutoSave<T>.ran(): T = (this as SeededAutoSave.Ran<T>).value

    /**
     * A page cut short is never written over an indexed save that holds more posts, whichever generation the index
     * names (the stable folder or another), while the index changes, or when it cannot be read; a complete page, or one
     * cut short that holds at least as many posts, is.
     */
    @Test
    fun aPageCutShortIsNeverWrittenOverAFullerSave() = runBlocking {
        for (indexed in listOf("seed-test-stable", "seed-test-fuller-gen")) {
            for ((page, saved, runs) in listOf(
                Triple(AutoSavePage(500, isTruncated = true), 900, false),
                Triple(AutoSavePage(900, isTruncated = true), 900, true),
                Triple(AutoSavePage(500, isTruncated = false), 900, true),
                Triple(AutoSavePage(950, isTruncated = true), 900, true),
            )) {
                var ran = false
                val outcome = withIndexedSeedStorageLock({ IndexedAutoSave(indexed, saved) }, "seed-test-stable", page) { ran = true }
                assertEquals(runs, ran, "$indexed $page over $saved")
                assertEquals(runs, outcome is SeededAutoSave.Ran, "$indexed $page over $saved")
            }
        }
        // Grown fuller between the look and the seed's lock.
        val answers = ArrayDeque(listOf(IndexedAutoSave("seed-test-grown", 400), IndexedAutoSave("seed-test-grown", 900)))
        var ran = false
        val grown = withIndexedSeedStorageLock({ answers.removeFirst() }, "seed-test-stable", AutoSavePage(500, true)) { ran = true }
        assertEquals(SeededAutoSave.KeptFullerSave, grown)
        assertEquals(false, ran)
        // Unknown: unreadable, or changing on every look.
        assertEquals(SeededAutoSave.KeptFullerSave,
            withIndexedSeedStorageLock({ error("index unreadable") }, "seed-test-stable", AutoSavePage(500, true)) { })
        var generation = 0
        assertEquals(SeededAutoSave.KeptFullerSave, withIndexedSeedStorageLock(
            { IndexedAutoSave("seed-test-cut-churn-${generation++}", 1) }, "seed-test-stable", AutoSavePage(500, true)) { })
    }

    private fun seedLockKey(storageId: String) =
        buildThreadStorageLockKey(storageId = storageId, baseDirectory = AUTO_SAVE_DIRECTORY)

    @Test
    fun seedReplacedBeforeItsLockIsTakenIsResolvedAgain() = runBlocking {
        // The index names gen1, which is replaced by gen2 (and deleted) before gen1 is locked.
        val answers = ArrayDeque(listOf("seed-test-gen1", "seed-test-gen2", "seed-test-gen2", "seed-test-gen2"))
        var lockedWhileSaving: Boolean? = null
        val seed = withIndexedSeedStorageLock(
            resolveIndexed = { IndexedAutoSave(answers.removeFirst(), 1) },
            stableStorageId = "seed-test-stable",
            page = complete,
        ) { seedStorageId ->
            lockedWhileSaving = ThreadStorageLockRegistry.withStorageLockOrNull(
                seedLockKey("seed-test-gen2"),
                waitTimeoutMillis = 10L
            ) { Unit } == null
            seedStorageId
        }.ran()
        assertEquals("seed-test-gen2", seed)
        assertEquals(true, lockedWhileSaving)
    }

    @Test
    fun seedThatKeepsChangingFallsBackToAnUnseededSave() = runBlocking {
        var generation = 0
        val seed = withIndexedSeedStorageLock(
            resolveIndexed = { IndexedAutoSave("seed-test-churn-${generation++}", 1) },
            stableStorageId = "seed-test-stable",
            page = complete,
        ) { it }.ran()
        assertNull(seed)
    }

    @Test
    fun stableOrMissingSeedRunsWithoutTakingAnotherLock() = runBlocking {
        assertEquals(
            "seed-test-stable",
            withIndexedSeedStorageLock({ IndexedAutoSave("seed-test-stable", 1) }, "seed-test-stable", complete) { it }.ran()
        )
        assertNull(withIndexedSeedStorageLock({ null }, "seed-test-stable", complete) { it }.ran())
        assertNull(withIndexedSeedStorageLock({ error("index unreadable") }, "seed-test-stable", complete) { it }.ran())
    }
}
