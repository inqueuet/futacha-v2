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
    private class Entry {
        var generation = 0L
        var open = 0
        val jobs = LinkedHashMap<Job, Long>()
    }

    /** One request: the key and the generation it opened. [close] it when done (jobs close by finishing). */
    inner class Ticket internal constructor(val key: K, val generation: Long) {
        // The key's record stays while this request is open (it counts in [Entry.open]).
        private val entry: Entry get() = entries.getValue(key)

        /** Whether no request of the key was opened after this one. */
        fun isCurrent(): Boolean = synchronized(entries) { entry.generation == generation }

        fun close() = synchronized(entries) {
            val entry = entry
            entry.open -= 1
            dropIfIdle(key, entry)
        }

        /**
         * Notes [job] as work of this request, closing it when the job ends. Give a job not started yet and start it
         * after this, so it is never running unnoted.
         */
        fun own(job: Job) {
            synchronized(entries) { entry.jobs[job] = generation }
            job.invokeOnCompletion {
                synchronized(entries) { entry.jobs.remove(job) }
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
    fun open(key: K): Ticket = synchronized(entries) {
        val entry = entries.getOrPut(key) { Entry() }
        entry.generation += 1
        entry.open += 1
        Ticket(key, entry.generation)
    }

    /** Runs [block] holding [key]'s lock (work and removals of one key take turns). */
    suspend fun <T> withLock(key: K, block: suspend () -> T): T = locks.withLock(key, block)

    /** The keys with a record now (for tests: nothing is left once every request is closed). */
    internal fun keysInUse(): Set<K> = synchronized(entries) { entries.keys.toSet() }

    private fun dropIfIdle(key: K, entry: Entry) {
        if (entry.open <= 0 && entry.jobs.isEmpty() && entries[key] === entry) entries.remove(key)
    }
}
