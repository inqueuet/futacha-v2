package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.state.room.savedthread.RoomSavedThreadIndexFixture
import com.valoser.futacha.shared.state.room.savedthread.WatchedCalls
import com.valoser.futacha.shared.state.room.savedthread.WatchedSavedThreadTables
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileSystem

/**
 * Where a sweep of [SavedThreadRepository] keeps the index. Each sweep is an abstract class run on both forms
 * (TestProofArchitectureTest): index.json, and the auto-save index tables the app uses once its database opened. The
 * sweeps ran on index.json alone, and no fault was ever put into a step of the tables.
 */
internal interface SweptSavedThreadIndex : AutoCloseable {
    /** A new run: an empty index, every call of which is told to [calls]. */
    fun startRun(calls: WatchedCalls)

    /** A new process over the same files and index: nothing of the index in memory, no write refused. */
    fun startProcess()

    /** [files] whose index of [root] takes no write until [startProcess]. */
    fun refusingWrites(files: FileSystem, root: String): FileSystem

    /** Fails when a good run's [calls] never wrote (or read) this form of the index: such a sweep tries nothing of it. */
    fun checkReached(calls: List<String>, writes: Boolean = true)
}

/** index.json: a file of the run's own disk, so its calls are the disk's. */
internal class SweptIndexJson : SweptSavedThreadIndex {
    override fun startRun(calls: WatchedCalls) = Unit
    override fun startProcess() = Unit
    override fun close() = Unit

    override fun refusingWrites(files: FileSystem, root: String): FileSystem = object : FileSystem by files {
        override suspend fun writeString(path: String, content: String): Result<Unit> =
            if (path.startsWith("$root/index.json")) Result.failure(java.io.IOException("disk full")) else files.writeString(path, content)
    }

    override fun checkReached(calls: List<String>, writes: Boolean) =
        check(calls.any { "/index.json" in it }) { "index.json was not reached: $calls" }
}

/** The auto-save index tables (Robolectric only). Made, it is where every repository on a path keeps its index. */
internal class SweptIndexTables(name: String) : SweptSavedThreadIndex {
    private var calls: WatchedCalls? = null
    private var refuses = false
    private val watched = object : WatchedCalls {
        override fun <T> call(name: String, make: () -> T): T {
            if (refuses && name == WatchedSavedThreadTables.COMMIT) throw android.database.sqlite.SQLiteFullException("disk full")
            return checkNotNull(calls) { "the tables are used before a run began" }.call(name, make)
        }
    }
    val fixture = RoomSavedThreadIndexFixture(name) { WatchedSavedThreadTables(it, watched) }.also { it.install() }

    override fun startRun(calls: WatchedCalls) {
        fixture.startOver()
        this.calls = calls
        refuses = false
    }

    override fun startProcess() {
        fixture.startProcess()
        refuses = false
    }

    override fun refusingWrites(files: FileSystem, root: String): FileSystem {
        refuses = true
        return object : FileSystem by files {}
    }

    override fun checkReached(calls: List<String>, writes: Boolean) {
        val wanted = if (writes) WatchedSavedThreadTables.COMMITTED else WatchedSavedThreadTables.TABLES
        check(calls.any { wanted in it }) { "no \"$wanted\" of the tables was reached: $calls" }
    }

    override fun close() = fixture.close()
}

/** The calls of the tables as steps of [fs]: the step a sweep fails or kills at may be one of them. */
internal fun stepsOf(fs: FaultyFileSystem) = object : WatchedCalls {
    override fun <T> call(name: String, make: () -> T): T {
        if (fs.stepOfAnotherStore(name)) throw android.database.sqlite.SQLiteDiskIOException("injected failure at $name")
        return make()
    }
}
