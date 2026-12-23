package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatApngMarkerCacheTest {
    @Test
    fun staticPngResultSurvivesGalleryReopenWithoutAnotherLoad() = runBlocking {
        coroutineScope {
            val cache = ToshiakiApngMarkerCache(this)
            var loadCount = 0
            val url = "https://dec.2chan.net/up2/src/fu7189334.png"

            val first = cache.getOrLoad(url) {
                loadCount += 1
                Result.success(false)
            }
            val reopened = cache.getOrLoad(url) {
                loadCount += 1
                error("cached static PNG must not be loaded again")
            }

            assertFalse(first.getOrThrow())
            assertFalse(reopened.getOrThrow())
            assertEquals(1, loadCount)
            assertEquals(1, cache.cachedEntryCount())
        }
    }

    @Test
    fun simultaneousBadgeRequestsShareOneRangeLoad() = runBlocking {
        coroutineScope {
            val cache = ToshiakiApngMarkerCache(this)
            val loadStarted = CompletableDeferred<Unit>()
            val releaseLoad = CompletableDeferred<Unit>()
            var loadCount = 0
            val url = "https://example.test/animated.png"

            val first = async {
                cache.getOrLoad(url) {
                    loadCount += 1
                    loadStarted.complete(Unit)
                    releaseLoad.await()
                    Result.success(true)
                }
            }
            loadStarted.await()
            val second = async {
                cache.getOrLoad(url) {
                    loadCount += 1
                    Result.success(false)
                }
            }
            yield()
            releaseLoad.complete(Unit)

            assertTrue(first.await().getOrThrow())
            assertTrue(second.await().getOrThrow())
            assertEquals(1, loadCount)
        }
    }

    /** A cell scrolled away stops the load once nobody else waits for it; one still waited for goes on. */
    @Test
    fun aLoadNobodyWaitsForIsStopped() = runBlocking {
        coroutineScope {
            val cache = ToshiakiApngMarkerCache(this)
            val started = CompletableDeferred<Unit>()
            var stopped = false
            val url = "https://example.test/left.png"
            val cell = async {
                cache.getOrLoad(url) {
                    started.complete(Unit)
                    try { kotlinx.coroutines.awaitCancellation() } finally { stopped = true }
                }
            }
            started.await()
            cell.cancel()
            cell.join()
            yield()
            assertTrue(stopped, "the load went on after the only cell waiting for it left")
            // Shared: one of two cells leaving does not stop the load the other still waits for.
            val release = CompletableDeferred<Unit>()
            val loading = CompletableDeferred<Unit>()
            val shared = "https://example.test/shared.png"
            val first = async { cache.getOrLoad(shared) { loading.complete(Unit); release.await(); Result.success(true) } }
            loading.await()
            val second = async { cache.getOrLoad(shared) { Result.success(false) } }
            yield()
            first.cancel()
            first.join()
            release.complete(Unit)
            assertTrue(second.await().getOrThrow())
            assertEquals(true, cache.get(shared))
        }
    }

    @Test
    fun failedLookupIsNotPermanentlyCached() = runBlocking {
        coroutineScope {
            val cache = ToshiakiApngMarkerCache(this)
            val url = "https://example.test/retry.png"

            assertTrue(cache.getOrLoad(url) { Result.failure(IllegalStateException("offline")) }.isFailure)
            assertTrue(cache.getOrLoad(url) { Result.success(true) }.getOrThrow())
            assertEquals(true, cache.get(url))
        }
    }
}
