package com.valoser.futacha.compat

import android.content.Context
import com.valoser.futacha.shared.mode.ExperienceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The store's writes run one at a time on its own queue, with no lock held while the file is written: clearing the
 * link a switch left (only if it is still that link) never removes a newer one saved at the same moment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExperienceProfileStoreWritesTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun clearingTheOldLinkNeverRemovesANewerOneSavedAtTheSameMoment() = runBlocking {
        repeat(200) { round ->
            val store = AndroidExperienceProfileStore(context, "writes_$round")
            val old = "https://may.2chan.net/b/res/$round.htm"
            val newer = "https://may.2chan.net/b/res/${round + 1_000}.htm"
            val first = store.askPendingThreadNavigation(old, ExperienceProfile.TOSHIAKI_COMPAT)
            store.savePendingThreadNavigation(first)
            listOf(
                async(Dispatchers.Default) { store.clearPendingThreadNavigation(first) },
                async(Dispatchers.Default) {
                    store.savePendingThreadNavigation(store.askPendingThreadNavigation(newer, ExperienceProfile.TOSHIAKI_COMPAT))
                },
            ).awaitAll()
            assertEquals("round $round", newer, store.readPendingThreadNavigation(ExperienceProfile.TOSHIAKI_COMPAT)?.url)
        }
    }

    /**
     * The screen of one mode acknowledges late (its write waits on the queue) while a later switch asked the same thread
     * again, for the same mode or the other: the later ask stays for the screen it was made for.
     */
    @Test fun aLateAcknowledgementNeverRemovesALaterAskOfTheSameThread() = runBlocking {
        for (later in ExperienceProfile.entries) {
            val store = AndroidExperienceProfileStore(context, "late_ack_$later")
            val thread = "https://may.2chan.net/b/res/100.htm"
            store.savePendingThreadNavigation(store.askPendingThreadNavigation(thread, ExperienceProfile.TOSHIAKI_COMPAT))
            val opened = checkNotNull(store.readPendingThreadNavigation(ExperienceProfile.TOSHIAKI_COMPAT))
            val laterAsk = store.askPendingThreadNavigation(thread, later)
            store.savePendingThreadNavigation(laterAsk)
            store.clearPendingThreadNavigation(opened)
            assertEquals("$later", laterAsk, store.readPendingThreadNavigation(later))
            // Its own acknowledgement removes it, and numbers go on rising after it.
            store.clearPendingThreadNavigation(laterAsk)
            assertEquals(null, store.readPendingThreadNavigation(later))
            assertTrue(store.askPendingThreadNavigation(thread, later).requestId > laterAsk.requestId)
        }
    }

    /** An ask kept by the version before asks were numbered is read as number 0 and acknowledged as that. */
    @Test fun anAskKeptBeforeNumbersIsReadAndAcknowledged() = runBlocking {
        val name = "unnumbered"
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putString("pending_thread_url", "https://may.2chan.net/b/res/7.htm")
            .putString("pending_thread_profile", ExperienceProfile.TOSHIAKI_COMPAT.persistedValue)
            .commit().let { check(it) }
        val store = AndroidExperienceProfileStore(context, name)
        val kept = checkNotNull(store.readPendingThreadNavigation(ExperienceProfile.TOSHIAKI_COMPAT))
        assertEquals(0L, kept.requestId)
        assertEquals(null, store.readPendingThreadNavigation(ExperienceProfile.FUTACHA))
        // A new ask never takes number 0.
        assertTrue(store.askPendingThreadNavigation("https://may.2chan.net/b/res/8.htm", ExperienceProfile.FUTACHA).requestId > 0L)
        store.clearPendingThreadNavigation(kept)
        assertEquals(null, store.readPendingThreadNavigation(ExperienceProfile.TOSHIAKI_COMPAT))
    }

    @Test fun aSwitchWrittenOnTheQueueIsReadBackAsWritten() = runBlocking {
        val store = AndroidExperienceProfileStore(context, "journal")
        val journal = store.beginSwitch(ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT)
        assertEquals(journal, store.readJournal())
        store.completeSwitch(store.persistRequestedProfile(journal))
        assertEquals(null, store.readJournal())
        assertEquals(ExperienceProfile.TOSHIAKI_COMPAT, store.readActiveProfile())
        assertEquals(ExperienceProfile.TOSHIAKI_COMPAT, store.activeProfile.value)
    }
}
