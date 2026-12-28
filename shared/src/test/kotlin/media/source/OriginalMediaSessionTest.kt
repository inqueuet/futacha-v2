package com.valoser.futacha.shared.media.source

import coil3.disk.DiskCache
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okio.Path.Companion.toPath
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class OriginalMediaSessionTest {
    private val request = OriginalMediaRequest("https://may.2chan.net/b/src/image.png")
    private val quota = 1024L * 1024

    /**
     * For the tests about what a changed cache holds: a reader refused after the 2 s of the app is right on a loaded
     * machine, and is tried on its own in [acquireBehindAReconfigurationWaitingForLeasesIsBounded].
     */
    private val notTheLimit = 30_000L

    @Test fun acquireWaitsForConfigurationAndRepeatedConfigurationKeepsCache(): Unit = runBlocking {
        val directory = Files.createTempDirectory("original-session").toFile()
        val calls = AtomicInteger()
        val cacheOpens = AtomicInteger()
        val session = OriginalMediaSession("test", { _, sink ->
            calls.incrementAndGet(); sink.writeUtf8("original")
            OriginalMediaInfo("image/png", 8, resolvedUrl = request.url)
        }, createCache = {
            cacheOpens.incrementAndGet()
            DiskCache.Builder().directory(it.directory).maxSizeBytes(it.maxBytes).build()
        })
        try {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { session.acquire(request) }
            assertFalse(waiting.isCompleted)
            assertEquals(0, calls.get())
            assertEquals(0, cacheOpens.get())
            val config = OriginalMediaCacheConfiguration(directory.path.toPath(), quota)
            session.configure(config)
            withTimeout(5000) { waiting.await() }.use { first ->
                repeat(3) { session.configure(config) }
                session.acquire(request).use { assertEquals(first.identity, it.identity) }
            }
            assertEquals(1, calls.get())
            assertEquals(1, cacheOpens.get())
        } finally { withTimeout(5000) { session.closeAndAwait() }; directory.deleteRecursively() }
    }

    @Test fun quotaChangeWaitsForOldLeasesBeforeReopeningTheSameDirectory(): Unit = runBlocking {
        val directory = Files.createTempDirectory("original-quota").toFile()
        val opens = AtomicInteger()
        val session = OriginalMediaSession("test", { _, sink ->
            sink.writeUtf8("bytes"); OriginalMediaInfo("image/png", 5, resolvedUrl = request.url)
        }, createCache = {
            opens.incrementAndGet()
            DiskCache.Builder().directory(it.directory).maxSizeBytes(it.maxBytes).build()
        }, changeWaitMillis = notTheLimit)
        try {
            val config = OriginalMediaCacheConfiguration(directory.path.toPath(), quota)
            session.configure(config)
            val old = session.acquire(request)
            session.configure(config.copy(maxBytes = quota / 2))
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { session.acquire(request.copy(allowNetwork = false)) }
            assertFalse(waiting.isCompleted)
            assertEquals(1, opens.get())
            assertEquals("bytes", old.readAt(0, 5).decodeToString())
            old.close()
            withTimeout(notTheLimit) { waiting.await() }.use { assertTrue(it.fromCache) }
            assertEquals(2, opens.get())
        } finally { withTimeout(5000) { session.closeAndAwait() }; directory.deleteRecursively() }
    }

    @Test fun quotaChangeReportsItsWaitAndSizeQueriesDoNotBlock(): Unit = runBlocking {
        val directory = Files.createTempDirectory("original-quota-wait").toFile()
        val session = OriginalMediaSession("test", { _, sink ->
            sink.writeUtf8("bytes"); OriginalMediaInfo("image/png", 5, resolvedUrl = request.url)
        }, shutdownReportIntervalMillis = 20L)
        try {
            val config = OriginalMediaCacheConfiguration(directory.path.toPath(), quota)
            session.configure(config)
            val old = session.acquire(request)
            assertEquals(OriginalMediaTransitionState.Idle, session.transitionState.value)

            session.configure(config.copy(maxBytes = quota / 2))
            withTimeout(5000) {
                session.transitionState.first { it == OriginalMediaTransitionState.WaitingForLeases(1) }
            }
            // The settings screen reads the size while a video still holds the old cache.
            withTimeout(1000) { session.sizeBytes() }

            old.close()
            withTimeout(5000) { session.transitionState.first { it == OriginalMediaTransitionState.Idle } }
        } finally { withTimeout(5000) { session.closeAndAwait() }; directory.deleteRecursively() }
    }

    @Test fun relocatingCacheDropsOldFilesAndClearForcesFreshBytes(): Unit = runBlocking {
        val root = Files.createTempDirectory("original-relocate").toFile()
        val calls = AtomicInteger()
        val session = OriginalMediaSession("test", { _, sink ->
            val text = "v${calls.incrementAndGet()}"; sink.writeUtf8(text)
            OriginalMediaInfo("image/png", text.length.toLong(), resolvedUrl = request.url)
        }, changeWaitMillis = notTheLimit)
        try {
            session.configure(OriginalMediaCacheConfiguration(root.resolve("first").path.toPath(), quota))
            val oldFile = session.acquire(request).use { it.file }
            session.configure(OriginalMediaCacheConfiguration(root.resolve("second").path.toPath(), quota))
            withTimeout(notTheLimit) { session.acquire(request) }.use { assertEquals("v2", it.readAt(0, 2).decodeToString()) }
            assertFalse(java.io.File(oldFile.toString()).exists())
            assertTrue(session.sizeBytes() > 0)
            session.clear()
            session.acquire(request).use { assertEquals("v3", it.readAt(0, 2).decodeToString()) }
        } finally { withTimeout(5000) { session.closeAndAwait() }; root.deleteRecursively() }
    }

    /** The cache folder changed while an original is fetched: the caller gets it from the new cache, not a failure. */
    @Test fun aFetchUnderWayWhenTheCacheMovesIsAskedAgainOfTheNewCache(): Unit = runBlocking {
        val root = Files.createTempDirectory("original-moving").toFile()
        val calls = AtomicInteger()
        val asked = CompletableDeferred<Unit>()
        val session = OriginalMediaSession("test", { _, sink ->
            if (calls.incrementAndGet() == 1) { asked.complete(Unit); awaitCancellation() }
            sink.writeUtf8("bytes"); OriginalMediaInfo("image/png", 5, resolvedUrl = request.url)
        }, changeWaitMillis = notTheLimit)
        try {
            session.configure(OriginalMediaCacheConfiguration(root.resolve("first").path.toPath(), quota))
            val fetching = async { session.acquire(request) }
            withTimeout(5000) { asked.await() }
            session.configure(OriginalMediaCacheConfiguration(root.resolve("second").path.toPath(), quota))
            withTimeout(notTheLimit) { fetching.await() }.use { assertEquals("bytes", it.readAt(0, 5).decodeToString()) }
            assertEquals(2, calls.get())
        } finally { withTimeout(5000) { session.closeAndAwait() }; root.deleteRecursively() }
    }

    @Test fun shutdownReleasesAnAcquireWaitingForInitialConfiguration(): Unit = runBlocking {
        val session = OriginalMediaSession("test", { _, _ -> error("No network expected") })
        supervisorScope {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { session.acquire(request) }
            session.closeAndAwait()
            withTimeout(5000) { assertFailsWith<IllegalStateException> { waiting.await() } }
        }
    }

    @Test fun briefDefaultLocationFromANewScreenDoesNotClearTheLiveCache(): Unit = runBlocking {
        val root = Files.createTempDirectory("original-settle").toFile()
        val calls = AtomicInteger()
        val session = OriginalMediaSession("test", { _, sink ->
            calls.incrementAndGet(); sink.writeUtf8("bytes")
            OriginalMediaInfo("image/png", 5, resolvedUrl = request.url)
        }, configurationSettleMillis = 200L, changeWaitMillis = notTheLimit)
        try {
            val saved = OriginalMediaCacheConfiguration(root.resolve("internal").path.toPath(), quota)
            session.configure(saved)
            val cached = session.acquire(request).use { it.file }
            // A recreated screen publishes its default location, then the saved one.
            session.configure(OriginalMediaCacheConfiguration(root.resolve("device").path.toPath(), quota))
            session.configure(saved)
            withTimeout(notTheLimit) { session.acquire(request.copy(allowNetwork = false)) }.use { assertTrue(it.fromCache) }
            assertTrue(java.io.File(cached.toString()).exists())
            assertEquals(1, calls.get())
        } finally { withTimeout(5000) { session.closeAndAwait() }; root.deleteRecursively() }
    }

    @Test fun acquireBehindAReconfigurationWaitingForLeasesIsBounded(): Unit = runBlocking {
        val directory = Files.createTempDirectory("original-bounded").toFile()
        val session = OriginalMediaSession("test", { _, sink ->
            sink.writeUtf8("bytes"); OriginalMediaInfo("image/png", 5, resolvedUrl = request.url)
        }, configurationSettleMillis = 1L, readyWaitTimeoutMillis = 10_000L, changeWaitMillis = 200L, shutdownReportIntervalMillis = 20L)
        var playing: OriginalMediaStore.Lease? = null
        try {
            val config = OriginalMediaCacheConfiguration(directory.path.toPath(), quota)
            session.configure(config)
            playing = session.acquire(request)
            session.configure(config.copy(maxBytes = quota / 2))
            withTimeout(5000) { session.transitionState.first { it != OriginalMediaTransitionState.Idle } }
            // Every reader falls back on this failure; a clear says it was not done, and the size is the old cache's.
            withTimeout(5000) {
                assertFailsWith<OriginalMediaCacheUnavailable> { session.acquire(request.copy(allowNetwork = false)) }
                assertFailsWith<OriginalMediaCacheUnavailable> { session.acquireForPlayback(request) }
                assertFailsWith<OriginalMediaCacheUnavailable> { session.clear() }
                assertTrue(session.sizeBytes() > 0)
            }
            playing!!.close()
            // The bound above is what this test is about. After the lease is gone the reconfiguration finishes on its
            // own time: each acquire still waits at most 200 ms, so a loaded machine (the statement-log run, 2026-12-11)
            // may need a second try. It must succeed from the cache within the 5 s.
            withTimeout(5000) {
                var lease: OriginalMediaStore.Lease? = null
                while (lease == null) {
                    lease = try { session.acquire(request.copy(allowNetwork = false)) }
                    catch (_: OriginalMediaCacheUnavailable) { null }
                    if (lease == null) delay(20)
                }
                lease
            }.use { assertTrue(it.fromCache) }
        } finally { playing?.close(); withTimeout(5000) { session.closeAndAwait() }; directory.deleteRecursively() }
    }
}
