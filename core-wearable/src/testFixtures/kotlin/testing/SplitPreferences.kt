package com.valoser.futacha.shared.testing

import android.content.SharedPreferences

/**
 * A SharedPreferences that keeps its memory and its disk apart, as Android's does: a commit puts the new values in
 * memory first and then writes the whole memory to the disk, or fails and leaves the disk as it was while the memory
 * keeps the new values. [restart] is a new process: the memory becomes what the disk holds. Every read shows the memory.
 *
 * [decide] picks each commit's outcome (by its number from 0; it runs after the memory changed, so a test can hold the
 * commit there, and [beforeCommit] before): [Outcome.WRITE], [Outcome.FAIL] (memory new, disk old,
 * answer false: what a full disk or a failed rename does), [Outcome.LOST] (written, answer false). [made] counts each
 * outcome made, so a sweep fails when one was never made. A commit that changes nothing while the disk holds the memory
 * writes nothing and answers true, as Android's does (no outcome is made for it). PreferencesCommitInstrumentedTest runs
 * the same script on the real system and compares.
 */
class SplitPreferences(var decide: (commit: Int) -> Outcome = { Outcome.WRITE }) : SharedPreferences {
    /** Called at the start of each commit (by its number), before the memory changes: a test may hold the commit there. */
    var beforeCommit: (commit: Int) -> Unit = {}

    enum class Outcome { WRITE, FAIL, LOST }

    private val memory = LinkedHashMap<String, Any?>()
    private val disk = LinkedHashMap<String, Any?>()
    private var commits = 0

    /** Android's memory and disk generations: a commit that changes the memory moves the first; a write answered true, the second. */
    private var memoryGeneration = 0
    private var diskGeneration = 0
    val made = mutableMapOf<Outcome, Int>()

    /** What the disk holds now (what a new process reads). */
    fun onDisk(): Map<String, Any?> = LinkedHashMap(disk)

    /** A new process: the memory is read from the disk again. */
    fun restart() {
        memory.clear()
        memory.putAll(disk)
        memoryGeneration = diskGeneration
    }

    /** Stored before the test begins: in memory and on disk alike. */
    fun preset(values: Map<String, Any?>) {
        memory.putAll(values)
        disk.putAll(values)
    }

    override fun getAll(): Map<String, *> = LinkedHashMap(memory)
    override fun getString(key: String, defValue: String?): String? = memory[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = memory[key] as? Set<String> ?: defValues
    override fun getInt(key: String, defValue: Int): Int = memory[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = memory[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = memory[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = memory[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = key in memory
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        private val removed = LinkedHashSet<String>()
        private var clear = false

        private fun put(key: String, value: Any?) = apply { changes[key] = value; removed -= key }
        override fun putString(key: String, value: String?) = if (value == null) remove(key) else put(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = if (values == null) remove(key) else put(key, values.toSet())
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String) = apply { removed += key; changes -= key }
        override fun clear() = apply { clear = true }

        override fun commit(): Boolean {
            beforeCommit(commits)
            // Android's order: clear, then the removes and puts, all in memory before any disk write.
            val before = LinkedHashMap(memory)
            if (clear) memory.clear()
            removed.forEach(memory::remove)
            memory.putAll(changes)
            if (memory != before) memoryGeneration++
            // Android writes nothing when the disk holds the memory already, and answers true (no outcome is made).
            if (memoryGeneration == diskGeneration) {
                commits++
                return true
            }
            val outcome = decide(commits++)
            made.merge(outcome, 1, Int::plus)
            return when (outcome) {
                Outcome.WRITE -> { writeDisk(); diskGeneration = memoryGeneration; true }
                // Android moves its disk generation only on a write it saw succeed: after a false answer the next commit,
                // even an empty one, writes again.
                Outcome.LOST -> { writeDisk(); false }
                Outcome.FAIL -> false
            }
        }

        override fun apply() {
            val _ = commit() // the answer is dropped, as apply() drops it
        }
    }

    private fun writeDisk() {
        disk.clear()
        disk.putAll(memory)
    }
}
