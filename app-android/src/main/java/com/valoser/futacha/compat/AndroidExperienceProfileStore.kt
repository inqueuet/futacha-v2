package com.valoser.futacha.compat

import android.content.Context
import android.content.SharedPreferences
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchJournal
import com.valoser.futacha.shared.mode.ModeSwitchPhase
import com.valoser.futacha.shared.mode.ModeSwitchRollbackStore
import com.valoser.futacha.shared.mode.nextExperienceProfileGeneration
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.commitEdits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// These commits are deliberate: the journal is the crash-recovery barrier for a mode switch.
// Every write runs on [writes], one at a time and off the caller's thread, with no lock held while the file is written;
// once begun it runs to its end (the queue's commit), and a write not known to be on disk ([PreferencesCommit.NotWritten])
// throws. After one, the memory may hold its values while the disk does not: no read of this store proves the write
// (a rollback is told what to undo, never reads it back). Reads take no lock: the two keys of a pending navigation are
// read from one snapshot of the file.
class AndroidExperienceProfileStore internal constructor(private val preferences: SharedPreferences) {
    constructor(context: Context, preferencesName: String = PREFERENCES_NAME) :
        this(context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE))

    /** Throws with [what] unless [result] is on disk. */
    private fun requireWritten(result: PreferencesCommit, what: String) = when (result) {
        PreferencesCommit.Written -> Unit
        is PreferencesCommit.NotWritten -> throw IllegalStateException(what, result.cause)
    }
    private val writes = WorkQueue("experience-profile-writes", maxRequests = 32, dispatcher = Dispatchers.IO.limitedParallelism(1))
    private val generationCommitMutex = Mutex()

    /**
     * [block] on [writes], to its end once begun; its failure is thrown to the caller as before. A cancelled caller waits
     * for it: what follows (the commit barrier let go, the coordinator's lock let go, the switch's rollback reading the
     * journal and the generation) then comes after the write, never beside it.
     */
    private suspend fun <T> written(point: String, block: () -> T): T =
        writes.run(WorkQueue.CallerCancel.WaitsForItsWork) {
            commit {
                experienceProfileWritePointForTest("$point.before")
                block().also { experienceProfileWritePointForTest("$point.after") }
            }
        }.getOrThrow()
    private val activeProfileState = MutableStateFlow(readActiveProfile())
    private val generationState = MutableStateFlow(readGeneration())

    val activeProfile: StateFlow<ExperienceProfile> = activeProfileState.asStateFlow()
    val generation: StateFlow<Long> = generationState.asStateFlow()

    fun readActiveProfile(): ExperienceProfile = ExperienceProfile.fromPersistedValue(
        preferences.getString(KEY_ACTIVE_PROFILE, null)
    )

    fun readGeneration(): Long = preferences.getLong(KEY_GENERATION, 0L)

    fun readPreferredFutachaIcon(): AppIconVariant = runCatching {
        AppIconVariant.valueOf(preferences.getString(KEY_PREFERRED_FUTACHA_ICON, null).orEmpty())
    }.getOrDefault(AppIconVariant.Current)

    suspend fun savePreferredFutachaIcon(variant: AppIconVariant) = written("icon") {
        requireWritten(preferences.commitEdits { putString(KEY_PREFERRED_FUTACHA_ICON, variant.name) }, "Failed to persist the app icon")
    }

    /**
     * Numbers a new ask of [url] for [target], on disk before the ask is kept: a keep that fails part way can still be taken
     * back by its number, and an ask is never mistaken for another one of the same thread (or the same thread for another mode).
     */
    suspend fun askPendingThreadNavigation(url: String, target: ExperienceProfile): PendingThreadNavigation = written("pending_ask") {
        val number = preferences.getLong(KEY_PENDING_THREAD_SEQUENCE, 0L) + 1L
        requireWritten(preferences.commitEdits { putLong(KEY_PENDING_THREAD_SEQUENCE, number) }, "Failed to number pending thread navigation")
        PendingThreadNavigation(number, url, target)
    }

    /**
     * Persists navigation that must survive the launcher-alias hand-off used by a
     * profile switch. The destination Activity acknowledges it only after the
     * requested screen has actually become active.
     */
    suspend fun savePendingThreadNavigation(request: PendingThreadNavigation) {
        written("pending") {
            requireWritten(
                preferences.commitEdits {
                    putString(KEY_PENDING_THREAD_URL, request.url)
                    putString(KEY_PENDING_THREAD_PROFILE, request.target.persistedValue)
                    putLong(KEY_PENDING_THREAD_REQUEST, request.requestId)
                },
                "Failed to persist pending thread navigation",
            )
        }
    }

    /** The ask kept for [target], read as one write left it; one kept before asks were numbered is number 0. */
    fun readPendingThreadNavigation(target: ExperienceProfile): PendingThreadNavigation? =
        pendingThreadNavigationOf(preferences.all)?.takeIf { it.target == target }

    private fun pendingThreadNavigationOf(snapshot: Map<String, *>): PendingThreadNavigation? {
        val target = ExperienceProfile.entries.firstOrNull { it.persistedValue == snapshot[KEY_PENDING_THREAD_PROFILE] } ?: return null
        val url = (snapshot[KEY_PENDING_THREAD_URL] as? String)?.takeIf(String::isNotBlank) ?: return null
        return PendingThreadNavigation((snapshot[KEY_PENDING_THREAD_REQUEST] as? Long) ?: 0L, url, target)
    }

    /**
     * Removes [request] only while it is the ask kept (its number, thread and mode in one read): a later ask, of the same
     * thread or for the other mode, stays for the screen it was made for.
     */
    suspend fun clearPendingThreadNavigation(request: PendingThreadNavigation) {
        written("pending_clear") {
            if (pendingThreadNavigationOf(preferences.all) != request) return@written
            removePendingThreadNavigation()
        }
    }

    /** Removes whatever ask is kept: a switch that carries no thread must not open one an earlier switch left. */
    suspend fun clearAnyPendingThreadNavigation() {
        written("pending_clear") { removePendingThreadNavigation() }
    }

    private fun removePendingThreadNavigation() {
        requireWritten(
            preferences.commitEdits {
                remove(KEY_PENDING_THREAD_URL)
                remove(KEY_PENDING_THREAD_PROFILE)
                remove(KEY_PENDING_THREAD_REQUEST)
            },
            "Failed to clear pending thread navigation",
        )
    }

    suspend fun beginSwitch(from: ExperienceProfile, to: ExperienceProfile): ModeSwitchJournal = written("begin") {
        val generation = nextExperienceProfileGeneration(readGeneration())
        val journal = ModeSwitchJournal(from, to, ModeSwitchPhase.SESSION_FLUSHED, generation)
        persistJournal(journal)
        journal
    }

    suspend fun beginSwitchWithCommitBarrier(
        from: ExperienceProfile,
        to: ExperienceProfile
    ): ModeSwitchJournal = generationCommitMutex.withLock {
        beginSwitch(from, to)
    }

    suspend fun advanceSwitch(journal: ModeSwitchJournal, phase: ModeSwitchPhase): ModeSwitchJournal = written("advance.$phase") {
        val advanced = journal.copy(phase = phase)
        persistJournal(advanced)
        advanced
    }

    suspend fun persistRequestedProfile(journal: ModeSwitchJournal): ModeSwitchJournal = written("persist") {
        val advanced = journal.copy(phase = ModeSwitchPhase.PROFILE_PERSISTED)
        requireWritten(
            preferences.commitEdits {
                putString(KEY_ACTIVE_PROFILE, journal.to.persistedValue)
                putLong(KEY_GENERATION, journal.generation)
                putString(KEY_JOURNAL_PHASE, advanced.phase.name)
            },
            "Failed to persist experience profile",
        )
        activeProfileState.value = journal.to
        generationState.value = journal.generation
        advanced
    }

    suspend fun persistRequestedProfileWithCommitBarrier(
        journal: ModeSwitchJournal
    ): ModeSwitchJournal = generationCommitMutex.withLock {
        persistRequestedProfile(journal)
    }

    suspend fun runIfGenerationCurrent(
        profile: ExperienceProfile,
        generation: Long,
        block: suspend () -> Unit
    ): Boolean = generationCommitMutex.withLock {
        if (!isGenerationCommitAllowed(profile, generation)) {
            false
        } else {
            block()
            true
        }
    }

    suspend fun completeSwitch(journal: ModeSwitchJournal) = written("complete") {
        requireWritten(
            preferences.commitEdits {
                remove(KEY_JOURNAL_FROM)
                remove(KEY_JOURNAL_TO)
                remove(KEY_JOURNAL_PHASE)
                remove(KEY_JOURNAL_GENERATION)
            },
            "Failed to clear mode switch journal",
        )
        activeProfileState.value = journal.to
        generationState.value = journal.generation
    }

    fun readJournal(): ModeSwitchJournal? {
        val from = preferences.getString(KEY_JOURNAL_FROM, null) ?: return null
        val to = preferences.getString(KEY_JOURNAL_TO, null) ?: return null
        val phase = preferences.getString(KEY_JOURNAL_PHASE, null) ?: return null
        val generation = preferences.getLong(KEY_JOURNAL_GENERATION, -1L).takeIf { it >= 0L } ?: return null
        return runCatching {
            ModeSwitchJournal(
                from = ExperienceProfile.fromPersistedValue(from),
                to = ExperienceProfile.fromPersistedValue(to),
                phase = ModeSwitchPhase.valueOf(phase),
                generation = generation
            )
        }.getOrNull()
    }

    fun isGenerationCurrent(profile: ExperienceProfile, generation: Long): Boolean =
        readActiveProfile() == profile && readGeneration() == generation

    fun isGenerationCommitAllowed(profile: ExperienceProfile, generation: Long): Boolean =
        readJournal() == null && isGenerationCurrent(profile, generation)

    fun captureGenerationIfCommitAllowed(profile: ExperienceProfile): Long? {
        val generation = readGeneration()
        return generation.takeIf { isGenerationCommitAllowed(profile, it) }
    }

    private fun persistJournal(journal: ModeSwitchJournal) {
        requireWritten(
            preferences.commitEdits {
                putString(KEY_JOURNAL_FROM, journal.from.persistedValue)
                putString(KEY_JOURNAL_TO, journal.to.persistedValue)
                putString(KEY_JOURNAL_PHASE, journal.phase.name)
                putLong(KEY_JOURNAL_GENERATION, journal.generation)
            },
            "Failed to persist mode switch journal",
        )
    }

    /** The journal operations a rollback uses ([com.valoser.futacha.shared.mode.rollBackFailedModeSwitch]), on this store. */
    internal fun asRollbackStore(): ModeSwitchRollbackStore = object : ModeSwitchRollbackStore {
        // Read after every write the switch gave ended ([written] holds a cancelled caller until then).
        override suspend fun readJournal() = this@AndroidExperienceProfileStore.readJournal()
        override suspend fun readGeneration() = this@AndroidExperienceProfileStore.readGeneration()
        override suspend fun writeJournal(journal: ModeSwitchJournal) {
            val _ = advanceSwitch(journal, journal.phase)
        }
        override suspend fun persistProfile(journal: ModeSwitchJournal) {
            val _ = persistRequestedProfileWithCommitBarrier(journal)
        }
        override suspend fun clearJournal(journal: ModeSwitchJournal) = completeSwitch(journal)
    }

    private companion object {
        const val PREFERENCES_NAME = "experience_profile_bootstrap"
        const val KEY_ACTIVE_PROFILE = "active_profile"
        const val KEY_GENERATION = "profile_generation"
        const val KEY_PREFERRED_FUTACHA_ICON = "preferred_futacha_icon"
        const val KEY_JOURNAL_FROM = "switch_from"
        const val KEY_JOURNAL_TO = "switch_to"
        const val KEY_JOURNAL_PHASE = "switch_phase"
        const val KEY_JOURNAL_GENERATION = "switch_generation"
        const val KEY_PENDING_THREAD_URL = "pending_thread_url"
        const val KEY_PENDING_THREAD_PROFILE = "pending_thread_profile"
        const val KEY_PENDING_THREAD_REQUEST = "pending_thread_request"
        const val KEY_PENDING_THREAD_SEQUENCE = "pending_thread_sequence"
    }
}

/**
 * Tests: called just before and just after each write of the profile store ("begin.before", "persist.after",
 * "advance.<phase>.before", ...). The debug build's MigrationKillPointProvider kills the process there
 * (tools/dev/mode-switch-kill.sh). Never set in a release build.
 */
@Volatile internal var experienceProfileWritePointForTest: (String) -> Unit = {}

/** A thread a mode switch asked [target] to open; [requestId] tells this ask from every other, of the same thread too. */
data class PendingThreadNavigation(val requestId: Long, val url: String, val target: ExperienceProfile)
