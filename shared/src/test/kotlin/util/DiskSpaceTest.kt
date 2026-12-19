package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** The free space for a write: the system's clearable cache is asked for only when it is short and would be enough. */
@RunWith(RobolectricTestRunner::class)
class DiskSpaceTest {
    private class Disk(var usable: Long, var clearable: Long, val allocateFails: Boolean = false, val unknownVolume: Boolean = false) {
        val asked = mutableListOf<Long>()
        fun freeFor(required: Long, mayClear: Boolean = true) = DiskSpace.freeFor(
            required,
            mayClear,
            usable = { usable },
            allocatable = { if (unknownVolume) throw IOException("no volume") else usable + clearable },
            allocate = { bytes ->
                asked += bytes
                if (allocateFails) {
                    usable += clearable / 2
                    throw IOException("could not clear enough")
                }
                usable += clearable
                clearable = 0
            },
        )
    }

    @Test fun enoughFreeSpaceAsksNothing() {
        val disk = Disk(usable = 100, clearable = 900)
        assertEquals(100, disk.freeFor(100))
        assertEquals(emptyList(), disk.asked)
    }

    @Test fun shortSpaceThatClearableCacheCoversIsMade() {
        val disk = Disk(usable = 100, clearable = 900)
        assertEquals(1000, disk.freeFor(500))
        assertEquals(listOf(500L), disk.asked)
    }

    @Test fun clearingThatWouldNotBeEnoughClearsNothing() {
        val disk = Disk(usable = 100, clearable = 300)
        assertEquals(100, disk.freeFor(500))
        assertEquals(emptyList(), disk.asked)
    }

    @Test fun aFailedAskCountsWhatWasClearedAndAnUnknownVolumeWhatIsFree() {
        val partly = Disk(usable = 100, clearable = 900, allocateFails = true)
        assertEquals(550, partly.freeFor(800))
        assertEquals(100, Disk(usable = 100, clearable = 900, unknownVolume = true).freeFor(500))
    }

    @Test fun theBoundaryIsExact() {
        assertEquals(500, Disk(usable = 500, clearable = 0).freeFor(500))
        assertEquals(499, Disk(usable = 499, clearable = 0).freeFor(500))
        val justEnough = Disk(usable = 499, clearable = 1)
        assertEquals(500, justEnough.freeFor(500))
        assertEquals(listOf(500L), justEnough.asked)
    }

    @Test fun onTheMainThreadNothingIsCleared() {
        val disk = Disk(usable = 100, clearable = 900)
        assertEquals(100, disk.freeFor(500, mayClear = false))
        assertEquals(emptyList(), disk.asked)
        // The real part on the test's main thread answers with the plain free space (a live disk: it moves between reads).
        val folder = ApplicationProvider.getApplicationContext<android.content.Context>().noBackupFilesDir
        val answer = DiskSpace.freeFor(ApplicationProvider.getApplicationContext(), folder, Long.MAX_VALUE)
        kotlin.test.assertTrue(answer in 0 until Long.MAX_VALUE, "$answer")
    }
}
