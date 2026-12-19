package com.valoser.futacha.shared.service

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Titles are hidden until the app has read the lock (the safe side for what the phone shows), but what is sent away
 * for the lock (the watch told to hide its titles) waits until the app read that the lock is set: a start does not hide
 * the watch's titles without a lock.
 */
class TitlesOutsideTheAppKnownTest {
    @After fun reset() = TitlesOutsideTheApp.resetForTest()

    @Test fun theLockIsKnownSetOnlyOnceTheAppReadIt() {
        TitlesOutsideTheApp.resetForTest()
        assertEquals("hidden until known", true, TitlesOutsideTheApp.hidden.value)
        assertEquals("not known yet", false, TitlesOutsideTheApp.lockKnownSet)
        TitlesOutsideTheApp.setLockSet(true) // already hidden: no change, but now known
        assertEquals(true, TitlesOutsideTheApp.lockKnownSet)
        TitlesOutsideTheApp.setLockSet(false)
        assertEquals(false, TitlesOutsideTheApp.lockKnownSet)
    }
}
