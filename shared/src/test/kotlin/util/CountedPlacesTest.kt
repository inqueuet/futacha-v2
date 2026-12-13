package com.valoser.futacha.shared.util

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CountedPlaces keeps each of its promises: never past the cap, each place given back once, never below 0. */
class CountedPlacesTest {
    @Test fun aPlaceIsGivenBackOnceHoweverManyTimesItIsTold() {
        val places = CountedPlaces(2)
        val a = assertNotNull(places.tryTake())
        val b = assertNotNull(places.tryTake())
        assertNull(places.tryTake(), "full")
        assertTrue(a.giveBack())
        repeat(5) { assertTrue(!a.giveBack(), "a second give-back changes nothing") }
        assertEquals(1, places.inUse())
        assertNotNull(places.tryTake(), "the place came back once")
        assertNull(places.tryTake(), "and only once: still full")
        assertTrue(b.giveBack())
    }

    /** Many threads take and give back at once, each place told to give back from two threads: always 0..max. */
    @Test fun neverPastTheCapNorBelowZeroUnderManyThreads() {
        val places = CountedPlaces(16)
        val pool = Executors.newFixedThreadPool(32)
        val cancels = Executors.newFixedThreadPool(32)
        val outside = AtomicInteger()
        val start = CountDownLatch(1)
        try {
            val jobs = (1..32).map {
                pool.submit {
                    start.await()
                    repeat(5_000) {
                        val place = places.tryTake()
                        val n = places.inUse()
                        if (n !in 0..16) outside.incrementAndGet()
                        if (place != null) {
                            // The work's end and a late cancel both give it back.
                            val other = cancels.submit { place.giveBack() }
                            val _ = place.giveBack()
                            other.get()
                        }
                    }
                }
            }
            start.countDown()
            jobs.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
            cancels.shutdownNow()
        }
        assertEquals(0, outside.get(), "the count left 0..16")
        assertEquals(0, places.inUse(), "every place came back, once")
        repeat(16) { assertNotNull(places.tryTake()) }
        assertNull(places.tryTake(), "the cap still holds")
    }
}
