package com.valoser.futacha.shared.util

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin

/**
 * Who owns the work on one target (a folder, a thread) when several requests for it can overlap: an add and a removal
 * of the same favourite, two saves of it. Each request opens a new generation of its key; a removal stops the work of
 * the generations before it and, holding the key's lock, acts only while it is still the newest ([Ticket.isCurrent]),
 * so a removal that waited can never undo an add made after it. A key's record lives while a request or a job of it
 * is open and is dropped after, so nothing builds up with every key ever used.
 */
internal class KeyedGenerations<K : Any> {
    // Opened only in a scoped form (withTicket, track): no hand-written close (2026-12-15).
    internal class Entry {
        var generation = 0L
        var open = 0
        val jobs = LinkedHashMap<Job, Long>()
    }

    /**
     * One request: the key and the generation it opened, in the key's record it opened it in. Made only by [withTicket]
     * (closed when its block ends) and [track] (closed when the job ends), so it is given back once whatever happens.
     */
    inner class Ticket internal constructor(val key: K, val generation: Long, private val entry: Entry) {
        // Closed once: a second close never takes another request's place in the record.
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * Whether this request is open and no request of the key was opened after it. A closed ticket is never current
         * again, also when its key's record was dropped and made anew (its generations start over).
         */
        fun isCurrent(): Boolean = synchronized(entries) {
            !closed.get() && entries[key] === entry && entry.generation == generation
        }

        internal fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(entries) {
                entry.open -= 1
                dropIfIdle(key, entry)
            }
        }

        /** Notes [job] as work of this request, closing it when the job ends. */
        internal fun own(job: Job) {
            synchronized(entries) { entry.jobs[job] = generation }
            job.invokeOnCompletion {
                synchronized(entries) {
                    entry.jobs.remove(job)
                    dropIfIdle(key, entry)
                }
                close()
            }
        }

        /** Stops (and waits for) the work of every request of the key opened before this one. */
        suspend fun stopOlderWork() {
            val older = synchronized(entries) { entry.jobs.filterValues { it < generation }.keys.toList() }
            older.forEach { it.cancelAndJoin() }
        }
    }

    private val entries = HashMap<K, Entry>()
    private val locks = KeyedMutex<K>()

    /** Opens a new generation of [key]: every request opened before it is now older. */
    private fun open(key: K): Ticket = synchronized(entries) {
        val entry = entries.getOrPut(key) { Entry() }
        entry.generation += 1
        entry.open += 1
        Ticket(key, entry.generation, entry)
    }

    /** Runs [block] as a new request of [key], given back when the block ends (a failure and a cancel included). */
    inline fun <T> withTicket(key: K, block: (Ticket) -> T): T {
        val ticket = openForScope(key)
        try {
            return block(ticket)
        } finally {
            ticket.closeForScope()
        }
    }

    /**
     * Notes [job] as a new request of [key], given back when the job ends. Give a job not started yet and start it
     * after this, so it is never running unnoted.
     */
    fun track(key: K, job: Job) = open(key).own(job)

    @PublishedApi internal fun openForScope(key: K): Ticket = open(key)

    @PublishedApi internal fun Ticket.closeForScope() = close()

    /** Runs [block] holding [key]'s lock (work and removals of one key take turns). */
    suspend fun <T> withLock(key: K, block: suspend () -> T): T = locks.withLock(key, block)

    /** The keys with a record now (for tests: nothing is left once every request is closed). */
    internal fun keysInUse(): Set<K> = synchronized(entries) { entries.keys.toSet() }

    private fun dropIfIdle(key: K, entry: Entry) {
        if (entry.open <= 0 && entry.jobs.isEmpty() && entries[key] === entry) entries.remove(key)
    }
}
