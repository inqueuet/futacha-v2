package com.valoser.futacha.shared.audio.voicevox

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Readers retain a verified pack while native code may map it. Metadata reads and
 * other speakers can proceed; replacement/deletion waits for all native users.
 *
 * Turns: what reads the data (a lease's verification, an inspection) and what changes it (a replacement, a delete) each
 * run in a [Turn]. Reading turns may overlap one another; a changing turn runs alone. The shown state of the data is
 * decided and shown inside one turn (the store shows it only through a turn), so a delete cannot come between the check
 * and what it showed.
 *
 * [mutex] only admits: it guards the counts and is never held while a turn runs. Verifying a pack hashes hundreds of MB,
 * and held over that, a status check and every other speaker waited for it (the lock rule lists no place here).
 *
 * A replacement or deletion can take minutes. Once one waits or runs, new readers are refused at once (the speaker falls
 * back to the system voice instead of staying silent), status checks skip, and inspections wait for it to end, so a
 * stream of readers cannot keep it waiting for ever. Each change that ran adds one to [changes], which a screen showing
 * the state watches to check again (a change by a runtime of an earlier screen is no longer missed).
 */
internal class VoiceAssetAccess {
    private val mutex = Mutex()
    private val readers = MutableStateFlow(0)
    private val writers = MutableStateFlow(0)
    private val writing = MutableStateFlow(false)
    private val changed = MutableStateFlow(0L)

    /** How many changes of the data ran (ended in any way: files may have changed even when one failed). */
    val changes: StateFlow<Long> = changed.asStateFlow()

    /** One reading or changing turn; open only while its block runs. */
    class Turn internal constructor(val changing: Boolean) {
        @Volatile internal var open = true
            private set
        internal fun end() { open = false }
    }

    /** True when a reading turn was let in; its reader place is then held until given back once. */
    private suspend fun admitReader(refuseWhileChanging: Boolean): Boolean = mutex.withLock {
        val changing = writers.value > 0 || writing.value
        if (!changing) readers.update { it + 1 }
        if (changing && refuseWhileChanging) throw VoicePackUnavailableException(VOICE_PACK_BUSY_MESSAGE)
        !changing
    }

    private suspend fun <T> reading(block: suspend Turn.() -> T): T {
        val turn = Turn(changing = false)
        try { return turn.block() } finally { turn.end(); readers.update { it - 1 } }
    }

    /** A verified pack held for native use: the reader place stays taken until the lease is closed (once). */
    @Suppress("TooGenericExceptionCaught") // whatever ends the load (a cancel too) gives the place back, then goes on
    suspend fun lease(load: suspend Turn.() -> VoicePack): VoicePackLease {
        // Refused before load: neither the invalid marker nor the shown state changes.
        admitReader(refuseWhileChanging = true)
        val turn = Turn(changing = false)
        val pack = try { turn.load() } catch (failure: Throwable) {
            readers.update { it - 1 }
            throw failure
        } finally { turn.end() }
        return VoicePackLease(pack) { readers.update { it - 1 } }
    }

    suspend fun <T> inspect(block: suspend Turn.() -> T): T {
        while (true) {
            if (admitReader(refuseWhileChanging = false)) return reading(block)
            combine(writers, writing) { waiting, busy -> waiting == 0 && !busy }.first { it }
        }
    }

    /** Null while the data is being replaced or deleted, or a change waits for its turn: a status refresh does not wait. */
    suspend fun <T> inspectUnlessMutating(block: suspend Turn.() -> T): T? =
        if (admitReader(refuseWhileChanging = false)) reading(block) else null

    suspend fun <T> mutate(block: suspend Turn.() -> T): T {
        writers.update { it + 1 }
        try {
            while (true) {
                val free = mutex.withLock { (readers.value == 0 && !writing.value).also { if (it) writing.value = true } }
                if (free) break
                combine(readers, writing) { count, busy -> count == 0 && !busy }.first { it }
            }
            val turn = Turn(changing = true)
            try { return turn.block() } finally {
                turn.end()
                changed.update { it + 1 }
                writing.value = false
            }
        } finally { writers.update { it - 1 } }
    }
}

internal const val VOICE_PACK_BUSY_MESSAGE = "音声データを取得・削除しています。終わるまで端末の音声で読み上げます"
