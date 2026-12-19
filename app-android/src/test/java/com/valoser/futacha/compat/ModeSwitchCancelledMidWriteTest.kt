package com.valoser.futacha.compat

import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The screen that started a mode switch goes away (its scope cancelled) while a write of the switch is past its commit
 * point: the caller is free at once and the write goes on. The rollback that follows must come after that write, or the
 * write lands last and leaves its journal (every commit gate then refuses until the next recovery). Each write of the
 * switch is held at two moments, just after its commit point (before the memory changes) and just after the memory
 * changed (before the disk), the caller cancelled there, then the write let go. Once all ended: a new process opens the
 * origin with no journal, at a generation past every one the switch began.
 */
class ModeSwitchCancelledMidWriteTest {
    @Test fun aSwitchCancelledDuringAnyWriteEndsBackInTheOriginWithNoJournal() = runBlocking {
        val clean = SplitPreferences()
        val generationBefore = AndroidExperienceProfileStore(clean).readGeneration()
        AndroidExperienceProfileStore(clean).let { store ->
            assertTrue(AndroidModeSwitchCoordinator(store, { _, _ -> }).switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current, false).isSuccess)
        }
        val writes = clean.made.getValue(Outcome.WRITE)
        var held = 0
        for (k in 1 until writes) for (afterMemory in listOf(false, true)) {
            val where = "write $k held ${if (afterMemory) "after the memory changed" else "before the memory changed"}"
            val reached = CountDownLatch(1)
            val release = CountDownLatch(1)
            val prefs = SplitPreferences()
            fun hold(index: Int) {
                if (index != k) return
                reached.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "$where: never let go" }
            }
            if (afterMemory) prefs.decide = { index -> hold(index); Outcome.WRITE } else prefs.beforeCommit = ::hold
            val store = AndroidExperienceProfileStore(prefs)
            val coordinator = AndroidModeSwitchCoordinator(store, { _, _ -> })
            val screen = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                coordinator.switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current, reconcileAliases = false)
            }
            assertTrue("$where: reached", reached.await(10, TimeUnit.SECONDS))
            held++
            screen.cancel()
            release.countDown()
            // The coordinator's rollback runs to its end whatever happens to the screen; a second switch waits for it.
            withTimeout(10_000) { runCatching { screen.await() } }
            // The rollback ran to its end under the coordinator's lock; a call that takes the lock comes after it, and
            // the disk then is what the rollback left.
            val afterRollback = withTimeout(10_000) { coordinator.recoverIfNeeded().let { prefs.onDisk() to it } }
            val leftByRollback = AndroidExperienceProfileStore(SplitPreferences().apply { preset(afterRollback.first) })
            assertNull("$where: the rollback left no journal: $afterRollback", leftByRollback.readJournal())
            assertTrue("$where: recovery found nothing left to do: $afterRollback", afterRollback.second.isSuccess)
            prefs.restart()
            val next = AndroidExperienceProfileStore(prefs)
            val profile = next.readActiveProfile()
            if (profile == ExperienceProfile.TOSHIAKI_COMPAT) {
                // The switch had ended before the cancel reached it: it is done, with no journal.
                assertNull("$where: switched, no journal", next.readJournal())
                continue
            }
            assertEquals("$where: back in the origin", ExperienceProfile.FUTACHA, profile)
            assertNull("$where: no journal left", next.readJournal())
            assertTrue("$where: past the generations begun: ${prefs.onDisk()}", next.readGeneration() > generationBefore + 1)
            assertTrue("$where: commit gates open", next.isGenerationCommitAllowed(ExperienceProfile.FUTACHA, next.readGeneration()))
        }
        assertEquals("every write held at both moments", 2 * (writes - 1), held)
    }

    /**
     * The commit gate of the old mode (work of its generation that commits only while it is current) stays shut while a
     * write of a cancelled switch goes on: the barrier is let go once that write ended, never beside it.
     */
    @Test fun noOldModeWorkCommitsWhileACancelledSwitchStillWrites() = runBlocking {
        for (k in listOf(1, 3)) { // the journal begun (the barrier shuts the gate); the new mode written (the journal does)
            val reached = CountDownLatch(1)
            val release = CountDownLatch(1)
            val prefs = SplitPreferences()
            prefs.beforeCommit = { index ->
                if (index == k) {
                    reached.countDown()
                    check(release.await(10, TimeUnit.SECONDS)) { "never let go" }
                }
            }
            val store = AndroidExperienceProfileStore(prefs)
            val generation = store.readGeneration()
            val coordinator = AndroidModeSwitchCoordinator(store, { _, _ -> })
            val screen = async(Dispatchers.Default) {
                coordinator.switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current, reconcileAliases = false)
            }
            assertTrue("write $k reached", reached.await(10, TimeUnit.SECONDS))
            screen.cancel()
            val ranWhileWriting = java.util.concurrent.atomic.AtomicBoolean(false)
            val writing = java.util.concurrent.atomic.AtomicBoolean(true)
            val oldWork = async(Dispatchers.Default) {
                store.runIfGenerationCurrent(ExperienceProfile.FUTACHA, generation) { if (writing.get()) ranWhileWriting.set(true) }
            }
            Thread.sleep(300)
            writing.set(false)
            release.countDown()
            withTimeout(10_000) { runCatching { screen.await() } }
            val _ = withTimeout(10_000) { oldWork.await() }
            assertTrue("write $k: no old-mode work committed while the switch's write went on", !ranWhileWriting.get())
        }
    }
}
