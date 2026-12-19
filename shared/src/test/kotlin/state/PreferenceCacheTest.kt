package com.valoser.futacha.shared.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The cached preference maps (own posts, per-board watch words, catalog modes) are what the storage holds: a change
 * reads the stored map strictly under its lock, and its write, once started, goes to its end, so the cache follows its
 * real outcome.
 *
 * Before 2026-12-15 a write that landed while its caller was cancelled put the old map back in the cache, and the next
 * change wrote over the landed one; and per-board watch words that could not be read were edited as an empty map, which
 * wrote over every stored board's words.
 */
class PreferenceCacheTest {
    private class HoldingStorage : BaseInMemoryPlatformStateStorage() {
        @Volatile var hold: CompletableDeferred<Unit>? = null
        val landed = CompletableDeferred<Unit>()

        override suspend fun updateSelfPostIdentifiersJson(value: String) {
            super.updateSelfPostIdentifiersJson(value)
            hold?.let { gate -> landed.complete(Unit); gate.await() }
        }
    }

    @Test fun anOwnPostSavedWhileItsCallerWasCancelledIsKeptByTheNextChange() = runBlocking {
        val storage = HoldingStorage()
        val store = AppStateStore(storage)
        try {
            val gate = CompletableDeferred<Unit>()
            storage.hold = gate
            val first = launch(Dispatchers.Default) { store.addSelfPostIdentifier("100", "5", "b") }
            withTimeout(10_000) { storage.landed.await() }
            first.cancel()
            storage.hold = null
            gate.complete(Unit)
            first.join()
            store.addSelfPostIdentifier("100", "6", "b")
            val stored = store.selfPostIdentifiersByThread.first().values.flatten().toSet()
            assertTrue("5" in stored && "6" in stored, "both own posts are kept: $stored")
        } finally {
            store.close()
        }
    }

    @Test fun mapsThatCannotBeReadAreNotWrittenOverByAnEdit() = runBlocking {
        val unreadable = "{\"b1\": [\"keep\"" // cut short: cannot be read
        for (kind in listOf("watch words", "catalog modes")) {
            val storage = BaseInMemoryPlatformStateStorage()
            when (kind) {
                "watch words" -> storage.updateBoardWatchWordsJson(unreadable)
                else -> storage.updateCatalogModeMapJson(unreadable)
            }
            val store = AppStateStore(storage)
            try {
                when (kind) {
                    // Below the store's own check (which refuses it first and tells the person): the change itself
                    // reads strictly under its lock, so a map found unreadable between the check and the change is
                    // not written over either.
                    "watch words" -> {
                        val listMap = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
                        val coordinator = AppStatePreferenceSnapshotCoordinator(
                            storage, Json, Mutex(), Mutex(), Mutex(), listMap, listMap, "test",
                        ) { if (it is kotlinx.coroutines.CancellationException) throw it }
                        runCatching { coordinator.mutateBoardWatchWordMap { it + ("b2" to listOf("new")) } }
                    }
                    else -> store.setCatalogMode("b2", com.valoser.futacha.shared.model.CatalogMode.entries.last())
                }
                val stored = when (kind) {
                    "watch words" -> storage.boardWatchWordsJson.first()
                    else -> storage.catalogModeMapJson.first()
                }
                assertEquals(unreadable, stored, "$kind: the stored map is left as it was")
            } finally {
                store.close()
            }
        }
    }
}
