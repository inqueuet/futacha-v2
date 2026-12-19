package com.valoser.futacha.shared.state.room.compat

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The answers of one store choice (the own-post marks, the saved-thread index, the notified ledger), one per opened user
 * database, with the hold (lease) each keeps on it. Every lease such a choice takes goes through here, so none is kept by
 * no one:
 *
 * - [Answer.OnTables]: the answer works on the database's tables, so it keeps the lease it was chosen with for as long as
 *   it is the answer.
 * - [Answer.Elsewhere]: the answer keeps nothing of the database; the lease is given back. It is recorded, so the next
 *   call with the same database gets it without choosing again.
 * - [Answer.NotDecided], or a failure or a cancel while choosing: nothing is recorded, the lease is given back, and the
 *   next call chooses again.
 * - A call that finds the answer already made for the database open now gives its own lease back.
 * - The database opened again (restored, set aside, replaced): the new answer takes the old one's place and the old
 *   answer's lease is given back. Before, the choices kept that lease nowhere, so the old connection stayed open for the
 *   rest of the process.
 *
 * The leases are given back after the choice's lock, each once: the last one closes the connection, and no database is
 * closed under a lock.
 */
internal class DatabaseDecisions<L : Any, S>(
    /** The opened database a lease holds (compared by identity). */
    private val databaseOf: (L) -> Any,
    /** Gives a lease back; called once per lease, never under the lock. */
    private val release: (L) -> Unit,
) {
    /** What a choice decided, and so what becomes of the lease it was chosen with. */
    sealed interface Answer<out S> {
        val value: S
        data class OnTables<out S>(override val value: S) : Answer<S>
        data class Elsewhere<out S>(override val value: S) : Answer<S>
        data class NotDecided<out S>(override val value: S) : Answer<S>
    }

    private class Decision<L, S>(val database: Any, val value: S, val kept: L?)

    private val mutex = Mutex()
    private val decisions = HashMap<String, Decision<L, S>>()

    /** The answer for the database [acquire] holds now: the one recorded for it, or what [decide] decides. */
    suspend fun choose(
        databaseName: String,
        acquire: suspend () -> L,
        decide: suspend (L) -> Answer<S>,
    ): S {
        val toRelease = ArrayList<L>()
        try {
            return mutex.withLock {
                val lease = acquire()
                var keptByTheAnswer = false
                try {
                    decisions[databaseName]?.takeIf { it.database === databaseOf(lease) }?.let { return@withLock it.value }
                    val answer = decide(lease)
                    if (answer !is Answer.NotDecided) {
                        keptByTheAnswer = answer is Answer.OnTables
                        val replaced = decisions.put(databaseName, Decision(databaseOf(lease), answer.value, lease.takeIf { keptByTheAnswer }))
                        replaced?.kept?.let(toRelease::add)
                    }
                    answer.value
                } finally {
                    if (!keptByTheAnswer) toRelease += lease
                }
            }
        } finally {
            toRelease.forEach(release)
        }
    }

    /** Whether the lock is held now (tests: no lease is given back under it). */
    internal val lockedForTest: Boolean get() = mutex.isLocked

    /** How many answers keep a lease now (tests). */
    internal suspend fun keptLeasesForTest(): Int = mutex.withLock { decisions.values.count { it.kept != null } }

    /** Tests: forgets the answers and gives their leases back. */
    internal suspend fun forgetForTest() {
        val toRelease = mutex.withLock { decisions.values.mapNotNull { it.kept }.also { decisions.clear() } }
        toRelease.forEach(release)
    }
}

/** The answers of a choice on the user's database, holding [CompatDatabases.Lease]s. */
internal fun <S> userDatabaseDecisions(): DatabaseDecisions<CompatDatabases.Lease, S> =
    DatabaseDecisions(databaseOf = { it.database }, release = { it.release() })
