package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * AppStateStoreTest's own-post cases (moved here unchanged but for the hooks below in 12-S4), run on DataStore's
 * value ([AppStateStoreOwnPostTest]) and on own_post (AppStateStoreOwnPostRoomTest, design part 2, 5-1).
 */
abstract class AppStateStoreOwnPostCases {
    protected val json = Json { ignoreUnknownKeys = true }
    private val selfPostSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    /** One place the own-post marks are kept, as a process sees it. */
    internal interface OwnPostStorage {
        /** The settings storage a store is made on. */
        val storage: PlatformStateStorage

        /** The same place as a new store of the app sees it (a new process, for the tables). */
        fun reopened(): PlatformStateStorage

        /** Writes of the own-post marks fail while true. */
        var failWrites: Boolean

        /** What is kept now (the value's JSON), read from the place itself. */
        suspend fun storedValue(): String?
    }

    internal abstract fun ownPostStorage(): OwnPostStorage

    @Test
    fun selfPostIdentifiersSurviveReopeningAfterMoreThanTwentyPosts() = runBlocking {
        val storage = ownPostStorage()
        val store = AppStateStore(storage.storage)
        val expected = (1..30).map { (1000 + it).toString() }
        expected.forEach { store.addSelfPostIdentifier("123", it, "b") }
        assertEquals(expected, store.selfPostIdentifiersByThread.first()["b::123"])
        assertEquals(expected, AppStateStore(storage.reopened()).selfPostIdentifiersByThread.first()["b::123"])
        store.removeSelfPostIdentifiersForThread("123", "b")
        assertEquals(emptyMap(), AppStateStore(storage.reopened()).selfPostIdentifiersByThread.first())
    }

    @Test
    fun selfPostIdentifierMutations_updateAndRollbackAsExpected() = runBlocking {
        val storage = ownPostStorage()
        val store = AppStateStore(storage.storage)

        store.addSelfPostIdentifier(threadId = "123", identifier = "ID:abc", boardId = "b")
        assertEquals(
            mapOf("b::123" to listOf("ID:abc")),
            store.selfPostIdentifiersByThread.first()
        )

        storage.failWrites = true
        // Not thrown since audit 2026-12-08 S03-01 (the reply was sent; a full disk closed the app): told through
        // lastStorageError, and the mark is rolled back as before.
        store.addSelfPostIdentifier(threadId = "123", identifier = "ID:def", boardId = "b")
        assertEquals("addSelfPostIdentifier", store.lastStorageError.value?.operation)
        assertTrue(store.lastStorageError.value?.message.orEmpty().isNotBlank())
        assertEquals(
            mapOf("b::123" to listOf("ID:abc")),
            store.selfPostIdentifiersByThread.first()
        )

        storage.failWrites = false
        store.removeSelfPostIdentifiersForThread(threadId = "123", boardId = "b")
        assertEquals(emptyMap(), store.selfPostIdentifiersByThread.first())

        store.addSelfPostIdentifier(threadId = "123", identifier = "ID:xyz", boardId = "b")
        store.clearSelfPostIdentifiers()
        assertEquals(emptyMap(), store.selfPostIdentifiersByThread.first())
        assertEquals(
            emptyMap(),
            json.decodeFromString(selfPostSerializer, storage.storedValue() ?: "{}")
        )
    }
}

/** The own-post cases on DataStore's value (today's place, and the place at 14). */
class AppStateStoreOwnPostTest : AppStateStoreOwnPostCases() {
    override fun ownPostStorage(): OwnPostStorage = object : OwnPostStorage {
        private val fake = FakePlatformStateStorage()
        override val storage: PlatformStateStorage get() = fake
        override fun reopened(): PlatformStateStorage = fake
        override var failWrites: Boolean
            get() = fake.failSelfPostIdentifiersUpdate
            set(value) { fake.failSelfPostIdentifiersUpdate = value }
        override suspend fun storedValue(): String? = fake.selfPostIdentifiersState.value
    }
}
