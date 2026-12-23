package com.valoser.futacha.shared.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry

class ThreadStorageLockRegistryTest {
    @Test
    fun withStorageLock_serializesAccessForSameStorageId() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()

        val first = async {
            ThreadStorageLockRegistry.withStorageLock("same") {
                events += "first-start"
                firstEntered.complete(Unit)
                releaseFirst.await()
                events += "first-end"
            }
        }

        firstEntered.await()

        val second = async {
            ThreadStorageLockRegistry.withStorageLock("same") {
                events += "second-start"
                secondEntered.complete(Unit)
            }
        }

        delay(20)
        assertTrue(!secondEntered.isCompleted)

        releaseFirst.complete(Unit)
        first.await()
        second.await()

        assertEquals(listOf("first-start", "first-end", "second-start"), events)
    }

    @Test
    fun withStorageLockOrNull_returnsNullWhenWaitTimeoutExpires() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        val first = async {
            ThreadStorageLockRegistry.withStorageLock("same-timeout") {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }

        firstEntered.await()

        val timedOut = ThreadStorageLockRegistry.withStorageLockOrNull(
            storageId = "same-timeout",
            waitTimeoutMillis = 20
        ) {
            "acquired"
        }

        assertNull(timedOut)

        releaseFirst.complete(Unit)
        first.await()

        val acquiredAfterRelease = ThreadStorageLockRegistry.withStorageLockOrNull(
            storageId = "same-timeout",
            waitTimeoutMillis = 200
        ) {
            "acquired"
        }

        assertEquals("acquired", acquiredAfterRelease)
    }

    /** A save's commit writes the index, and a save refused there removes its own folder: both ask for the lock it holds. */
    @Test
    fun aSaveGoesOnUnderItsOwnLockAndEveryoneElseWaits() = runBlocking {
        val answer = withTimeout(5_000) {
            ThreadStorageLockRegistry.withFolderOfASave("a-save", 1_000) { coroutineScope {
                val other = async(kotlinx.coroutines.Dispatchers.Default) {
                    ThreadStorageLockRegistry.withStorageLockOrNull("a-save", 20) { "another's" }
                }
                val another = ThreadStorageLockRegistry.withFolderOfASave("another-folder", 20) {
                    ThreadStorageLockRegistry.withStorageLock("a-save") { "both held" }
                }
                listOf(
                    ThreadStorageLockRegistry.withStorageLock("a-save") { "its own" },
                    ThreadStorageLockRegistry.withStorageLockOrNull("a-save", 20) { "its own" },
                    ThreadStorageLockRegistry.withFolderOfAnAutoSave("a-save") { "its own" },
                    another, other.await()
                )
            } }
        }
        // A child of the save works for it, and goes on as the save does.
        assertEquals(listOf("its own", "its own", "its own", "both held", "another's"), answer)
        val outside = async { ThreadStorageLockRegistry.withStorageLockOrNull("a-save", 200) { "free again" } }
        assertEquals("free again", outside.await())
        ThreadStorageLockRegistry.withFolderOfASave("a-save", 200) {
            val refused = CompletableDeferred<String?>()
            val _ = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                refused.complete(ThreadStorageLockRegistry.withStorageLockOrNull("a-save", 20) { "taken" })
            }
            assertNull(withTimeout(5_000) { refused.await() }, "someone else's work waits, and gives up")
        }
        Unit
    }

    @Test
    fun withStorageLock_allowsDifferentStorageIdsToProceedConcurrently() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseBoth = CompletableDeferred<Unit>()

        val first = async {
            ThreadStorageLockRegistry.withStorageLock("storage-a") {
                firstEntered.complete(Unit)
                secondEntered.await()
                releaseBoth.await()
                "a"
            }
        }

        val second = async {
            ThreadStorageLockRegistry.withStorageLock("storage-b") {
                secondEntered.complete(Unit)
                firstEntered.await()
                releaseBoth.await()
                "b"
            }
        }

        withTimeout(500) {
            firstEntered.await()
            secondEntered.await()
        }

        releaseBoth.complete(Unit)

        assertEquals("a", first.await())
        assertEquals("b", second.await())
    }
}
