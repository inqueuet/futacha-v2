package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/**
 * A file system for the tests that behaves as the devices do when things go wrong, so every save path can be tried
 * against each failure in turn ([sweepFileFaults]).
 *
 * Writes behave as on the devices: `writeBytes`/`writeString` of a path (and of a [SaveLocation.Path]) write
 * elsewhere and swap in, so a failed one leaves the old file; a streamed write, and every write to a chosen folder
 * ([SaveLocation.TreeUri]), empties the file first and grows it, so a failed one leaves a cut file. One step (every
 * call is a step, counted from 1) can be made to fail:
 * - a write in place keeps the first half of what it was given, then fails; a swapped-in write changes nothing;
 * - a delete, rename, replace, directory creation or read fails and changes nothing;
 * - "is it there" answers "no" (as a provider that cannot tell answers), a listing answers "empty", a size 0.
 * [blindLookups] makes every "is it there" answer "no" without counting as the fault.
 * Renames refuse a name that is taken, as on the devices ([renameIfAbsent]).
 *
 * The process can be killed at one step ([dieAt]): a write in place keeps the first half of what it was given, any
 * other call does nothing, and from then on every call throws [ProcessDied] without touching the files - the
 * clean-ups in catch and finally run, as they would not on a device, but they cannot change anything. [restart] then
 * gives the files to the next start of the app.
 */
internal class FaultyFileSystem : WholeReadFileSystemDefaults {
    private val files = LinkedHashMap<String, ByteArray>()
    private val directories = linkedSetOf("/")

    /** The step that fails (1 = the first call), or null for none. */
    var failAt: Int? = null
    /** The step at which the process is killed, or null for none (see the class notes). */
    var dieAt: Int? = null
    /** Whether the process was killed: every call throws [ProcessDied] until [restart]. */
    var dead = false
        private set
    var blindLookups = false
    var steps = 0
        private set
    /** Each step's call, for a failing test's message. */
    val log = ArrayList<String>()
    /** The call that was made to fail, if one was. */
    var failed: String? = null
        private set

    /**
     * Another app at work: the step numbered [takeNameAt], when it takes a name (the target of [renameIfAbsent] or the
     * file of [writeIntoNewFile]) that is free, finds that another app has just made a file there holding [theirs]; when
     * it is a lookup ([exists]) of a free name, the lookup answers "free" and another app makes the file right after.
     */
    var takeNameAt: Int? = null
    val theirs = ByteArray(7) { 9 }
    /** The path (from the root) another app took, if it did. */
    var takenByAnother: String? = null
        private set

    private fun anotherAppTakes(p: String) = synchronized(this) {
        if (steps == takeNameAt && p !in files && p !in directories) {
            ensureParent(p)
            files[p] = theirs.copyOf()
            owners[p] = Any()
            takenByAnother = p
            log += "$steps another app made $p"
        }
    }

    /** The next start of the app: the files as the killed process left them, nothing failing. */
    fun restart() {
        dead = false
        dieAt = null
        resetCounting()
    }

    fun resetCounting(failAt: Int? = null, takeNameAt: Int? = null, swapAfterMadeAt: Int? = null) {
        cancelAt = null
        cancelLosesAnswer = false
        cancelJob = null
        cancelled = false
        failedOwnStep = false
        this.takeNameAt = takeNameAt
        this.swapAfterMadeAt = swapAfterMadeAt
        takenByAnother = null
        steps = 0
        log.clear()
        failed = null
        this.failAt = failAt
    }

    /**
     * Another app makes [bytes] under [relativePath] of [base] while this app is not running (no step is counted).
     * Returns the path from the root, as [snapshot] names it.
     */
    fun anotherAppMakes(base: SaveLocation, relativePath: String, bytes: ByteArray): String = synchronized(this) {
        val p = normalize(at(base, relativePath))
        ensureParent(p)
        files[p] = bytes.copyOf()
        owners[p] = Any()
        p
    }

    /** Every file and its bytes now (paths from the root, as `/a/b`). */
    fun snapshot(): Map<String, List<Byte>> = synchronized(this) { files.mapValues { it.value.toList() } }

    /**
     * The step at which the job running the save is cancelled, or null for none. With [cancelLosesAnswer] false, the
     * cancel comes just before the call, which then does nothing; with it true, the call does its work and the caller
     * gets the cancellation instead of the answer (as `withContext(Dispatchers.IO)` does on the devices). Either way
     * every later call throws the cancellation at once, except in a `NonCancellable` block. [cancelJob] is the job
     * that is cancelled (the sweep's own).
     */
    var cancelAt: Int? = null
    var cancelLosesAnswer = false
    var cancelJob: kotlinx.coroutines.Job? = null
    /** Whether the step [failAt] was reached (and failed) in this run. */
    var failedOwnStep = false
        private set
    /** Whether the cancel was made in this run. */
    var cancelled = false
        private set

    private suspend fun step(call: String): Boolean {
        currentCoroutineContext().ensureActive()
        val fails = countStep(call)
        if (steps == cancelAt && !cancelled) {
            cancelled = true
            synchronized(this) { log += "$steps the save was cancelled ${if (cancelLosesAnswer) "while" else "before"} $call" }
            checkNotNull(cancelJob) { "a cancel needs the job to cancel" }.cancel()
            if (!cancelLosesAnswer) currentCoroutineContext().ensureActive()
        }
        return fails
    }

    /** The answer of a call, lost to a cancel that came while the call ran (see [cancelAt]). */
    private suspend fun <T> answer(value: T): T {
        currentCoroutineContext().ensureActive()
        return value
    }

    private fun countStep(call: String): Boolean = synchronized(this) {
        if (dead) throw ProcessDied(call)
        steps += 1
        log += "$steps $call"
        val dies = steps == dieAt
        if (steps == failAt) failedOwnStep = true
        val fail = steps == failAt || dies
        if (fail) failed = "$steps $call"
        // A write in place keeps half of what it is given first; any other call dies before it does anything.
        if (dies && !writesInPlace(call)) {
            dead = true
            throw ProcessDied(call)
        }
        fail
    }

    private fun writesInPlace(call: String) =
        call.startsWith("writeByteStream ") || call.startsWith("writeBytes(tree) ") || call.startsWith("appendBytes ")

    /** The failure of the failing step; at the step the process dies at, the death. */
    private fun injected(call: String): IOException {
        if (dieAt != null && steps == dieAt) {
            dead = true
            throw ProcessDied(call)
        }
        return IOException("injected failure at $call")
    }

    // ---- paths ----

    override suspend fun createDirectory(path: String): Result<Unit> = guarded("createDirectory $path") {
        ensureDirectory(normalize(path))
    }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = swapIn("writeBytes $path", path, bytes)

    override suspend fun appendBytes(path: String, bytes: ByteArray): Result<Unit> {
        val p = normalize(path)
        if (step("appendBytes $path")) {
            synchronized(this) { ensureParent(p); files[p] = (files[p] ?: ByteArray(0)) + bytes.copyOf(bytes.size / 2) }
            return Result.failure(injected("appendBytes $path"))
        }
        synchronized(this) { ensureParent(p); files[p] = (files[p] ?: ByteArray(0)) + bytes }
        return answer(Result.success(Unit))
    }

    override suspend fun writeByteStream(path: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> =
        write("writeByteStream $path", path, block)

    override suspend fun writeString(path: String, content: String): Result<Unit> =
        writeBytes(path, content.encodeToByteArray())

    override suspend fun readBytes(path: String): Result<ByteArray> {
        val p = normalize(path)
        if (step("readBytes $path")) return Result.failure(injected("readBytes $path"))
        return synchronized(this) { files[p]?.copyOf() }?.let { Result.success(it) }
            ?: Result.failure(java.io.FileNotFoundException(path))
    }

    override suspend fun readString(path: String): Result<String> = readBytes(path).map { it.decodeToString() }

    override suspend fun delete(path: String): Result<Unit> {
        val p = normalize(path)
        if (step("delete $path")) return Result.failure(injected("delete $path"))
        synchronized(this) {
            owners.remove(p)
            if (files.remove(p) == null && p in directories && files.keys.none { it.startsWith("$p/") }) directories.remove(p)
        }
        return answer(Result.success(Unit))
    }

    override suspend fun deleteRecursively(path: String): Result<Unit> {
        val p = normalize(path)
        if (step("deleteRecursively $path")) return Result.failure(injected("deleteRecursively $path"))
        synchronized(this) {
            files.remove(p)
            files.keys.removeAll { it.startsWith("$p/") }
            owners.keys.removeAll { it == p || it.startsWith("$p/") }
            directories.removeAll { it == p || it.startsWith("$p/") }
        }
        return answer(Result.success(Unit))
    }

    override suspend fun exists(path: String): Boolean {
        val p = normalize(path)
        // A lookup that fails throws (FileSystem.exists): answered "not there", a failure read as the truth and a file
        // that was there was taken for gone. [blindLookups] is the lying provider, for the tests that need one.
        if (step("exists $path")) throw injected("exists $path")
        if (blindLookups) return false
        val there = synchronized(this) { p in files || p in directories }
        // Found free, then made by another app right after the look.
        if (!there) anotherAppTakes(p)
        return answer(there)
    }

    override suspend fun getFileSize(path: String): Long {
        val p = normalize(path)
        // A lookup that fails throws (FileSystem.getFileSize); it is never an answer.
        if (step("getFileSize $path")) throw injected("getFileSize $path")
        return synchronized(this) { files[p]?.size?.toLong() ?: 0L }
    }

    override suspend fun listFiles(directory: String): List<String> {
        val d = normalize(directory)
        if (step("listFiles $directory")) throw injected("listFiles $directory")
        return synchronized(this) { children(d) }
    }

    override fun getAppDataDirectory(): String = "/data"

    override fun resolveAbsolutePath(relativePath: String): String =
        if (relativePath.startsWith("/")) normalize(relativePath) else normalize("/data/$relativePath")

    // ---- locations (a location is the folder of its path, uri or bookmark) ----

    private fun at(base: SaveLocation, relativePath: String): String {
        val root = when (base) {
            is SaveLocation.Path -> base.path
            is SaveLocation.TreeUri -> "/tree/" + base.uri.hashCode().toUInt()
            is SaveLocation.Bookmark -> "/bookmark/" + base.bookmarkData.hashCode().toUInt()
        }
        return if (relativePath.isBlank()) root else "$root/$relativePath"
    }

    override suspend fun createDirectory(base: SaveLocation, relativePath: String) = createDirectory(at(base, relativePath))
    override suspend fun writeBytes(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit> =
        if (base is SaveLocation.Path) writeBytes(at(base, relativePath), bytes)
        else write("writeBytes(tree) $relativePath", at(base, relativePath), block = { it.write(bytes, 0, bytes.size) })
    override suspend fun appendBytes(base: SaveLocation, relativePath: String, bytes: ByteArray) = appendBytes(at(base, relativePath), bytes)
    override suspend fun writeByteStream(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit) =
        writeByteStream(at(base, relativePath), block)
    override suspend fun writeString(base: SaveLocation, relativePath: String, content: String) =
        writeBytes(base, relativePath, content.encodeToByteArray())
    override suspend fun readBytes(base: SaveLocation, relativePath: String) = readBytes(at(base, relativePath))
    override suspend fun readString(base: SaveLocation, relativePath: String) = readString(at(base, relativePath))
    override suspend fun exists(base: SaveLocation, relativePath: String) = exists(at(base, relativePath))
    override suspend fun getFileSize(base: SaveLocation, relativePath: String) = getFileSize(at(base, relativePath))
    override suspend fun listFiles(base: SaveLocation, directory: String) = listFiles(at(base, directory))
    override suspend fun listFilesOrThrow(base: SaveLocation, directory: String): List<String> {
        val d = normalize(at(base, directory))
        if (step("listFilesOrThrow $directory")) throw injected("listFilesOrThrow $directory")
        return synchronized(this) { children(d) }
    }
    override suspend fun delete(base: SaveLocation, relativePath: String) = deleteRecursively(at(base, relativePath))
    override suspend fun resolveSavedFile(base: SaveLocation, relativePath: String) =
        runSuspendCatchingPreservingCancellation { resolvePathSavedFile(base, relativePath) }

    /**
     * One step makes the file (the name is checked and taken together, as File.createNewFile and a provider's
     * createFile do), the next writes into that very file. With [swapAfterMadeAt] at the making step, another app
     * replaces the file under the name right after it was made: the write then goes into the file this call made, now
     * under no name (as into an unlinked document), and a failed write removes only that.
     */
    override suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean> {
        val p = normalize(at(base, relativePath))
        if (step("createNewFile $relativePath")) return Result.failure(injected("createNewFile $relativePath"))
        anotherAppTakes(p)
        val made = synchronized(this) {
            if (p in files || p in directories) return Result.success(false)
            ensureParent(p)
            files[p] = ByteArray(0)
            val doc = Any()
            owners[p] = doc
            if (steps == swapAfterMadeAt) {
                files[p] = theirs.copyOf()
                owners[p] = Any()
                takenByAnother = p
                log += "$steps another app replaced $p"
            }
            doc
        }
        fun removeMade() = synchronized(this) { if (owners[p] === made) { files.remove(p); owners.remove(p) } }
        val result = try {
            write("writeByteStream $relativePath", p, block, made)
        } catch (failure: Throwable) {
            if (failure !is ProcessDied) removeMade()
            throw failure
        }
        if (result.isFailure) removeMade()
        // As a provider says of a document another app removed: the write did not land under the name.
        if (result.isSuccess && synchronized(this) { owners[p] !== made }) {
            return Result.failure(IOException("the file made for $relativePath is no longer under its name"))
        }
        return answer(result.map { true })
    }

    /** Which made file is under each name (see [writeIntoNewFile]). */
    private val owners = HashMap<String, Any>()

    /** The making step after which another app replaces the file just made (see [writeIntoNewFile]). */
    var swapAfterMadeAt: Int? = null

    override fun supportsAtomicReplace(base: SaveLocation): Boolean = base is SaveLocation.Path

    override suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String): Result<Unit> {
        val from = normalize(at(base, fromRelative))
        val to = normalize(at(base, toRelative))
        if (step("replaceAtomically $fromRelative -> $toRelative")) return Result.failure(injected("replaceAtomically"))
        synchronized(this) {
            val bytes = files.remove(from) ?: return Result.failure(java.io.FileNotFoundException(fromRelative))
            files[to] = bytes
            moveOwner(from, to)
        }
        return answer(Result.success(Unit))
    }

    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> {
        val from = normalize(at(base, fromRelative))
        val to = normalize(at(base, toRelative))
        if (step("renameIfAbsent $fromRelative -> $toRelative")) return Result.failure(injected("renameIfAbsent"))
        anotherAppTakes(to)
        synchronized(this) {
            if (to in files || to in directories) return Result.success(RenameOutcome.Taken)
            val bytes = files.remove(from) ?: return Result.failure(java.io.FileNotFoundException(fromRelative))
            files[to] = bytes
            moveOwner(from, to)
        }
        return answer(Result.success(RenameOutcome.Renamed(toRelative)))
    }

    // ---- inside ----

    private suspend fun guarded(call: String, action: () -> Unit): Result<Unit> {
        if (step(call)) return Result.failure(injected(call))
        synchronized(this) { action() }
        return answer(Result.success(Unit))
    }

    private suspend fun swapIn(call: String, path: String, bytes: ByteArray): Result<Unit> {
        val p = normalize(path)
        if (step(call)) return Result.failure(injected(call))
        synchronized(this) { ensureParent(p); files[p] = bytes.copyOf(); owners.remove(p) }
        return answer(Result.success(Unit))
    }

    /** A rename keeps who the file is (as an inode or a document does). */
    private fun moveOwner(from: String, to: String) {
        val owner = owners.remove(from)
        if (owner != null) owners[to] = owner else owners.remove(to)
    }

    private fun identityOf(owner: Any?): String? = owner?.let { "doc-${System.identityHashCode(it)}" }

    override suspend fun fileIdentity(base: SaveLocation, relativePath: String): String? {
        val p = normalize(at(base, relativePath))
        if (step("fileIdentity $relativePath")) throw injected("fileIdentity $relativePath")
        return synchronized(this) { if (p in files) identityOf(owners[p]) else null }
    }

    /** As on the devices: the file is emptied first and grows as it is written; a failure leaves what was written. */
    private suspend fun write(call: String, path: String, block: suspend (FileWriteSink) -> Unit, doc: Any? = null): Result<Unit> {
        val p = normalize(path)
        val fail = step(call)
        // Into the made file [doc] while it is under the name; once another app replaced it, into nothing.
        fun ours() = doc == null || owners[p] === doc
        synchronized(this) { if (ours()) { ensureParent(p); files[p] = ByteArray(0) } }
        var given = 0L
        // Whether this write is the step the process dies at, decided now: the block may make other calls before its
        // first byte (a copy says who its file is first), and a death judged by the step counted then became a plain
        // failure, so no sweep ever killed the process in the middle of such a write.
        val dies = synchronized(this) { steps == dieAt }
        fun ending(): Throwable = if (dies) {
            dead = true
            ProcessDied(call)
        } else {
            IOException("injected failure at $call")
        }
        val sink = object : FileWriteSink {
            override val identity: String? = identityOf(doc)
            override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (dead) throw ProcessDied(call)
                require(offset >= 0 && length >= 0 && offset + length <= bytes.size)
                val keep = if (fail) (length / 2).coerceAtLeast(0) else length
                synchronized(this@FaultyFileSystem) { if (ours()) files[p] = (files[p] ?: ByteArray(0)) + bytes.copyOfRange(offset, offset + keep) }
                given += length
                if (fail) throw ending()
            }
        }
        return try {
            block(sink)
            if (fail) throw ending()
            answer(Result.success(Unit))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (died: ProcessDied) {
            throw died
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            Result.failure(error)
        }
    }

    private fun children(d: String): List<String> {
        val prefix = if (d == "/") "/" else "$d/"
        return (files.keys.asSequence() + directories.asSequence())
            .filter { it.startsWith(prefix) && it != d }
            .map { it.removePrefix(prefix).substringBefore('/') }
            .distinct().toList()
    }

    private fun ensureParent(p: String) = ensureDirectory(p.substringBeforeLast('/', "/").ifEmpty { "/" })

    private fun ensureDirectory(p: String) {
        var current = ""
        p.removePrefix("/").split('/').filter { it.isNotEmpty() }.forEach { current += "/$it"; directories += current }
    }

    /** A relative path is in the app's own folder ([getAppDataDirectory]), as on the devices. */
    private fun normalize(path: String): String {
        val cleaned = path.trim().replace('\\', '/')
        val parts = cleaned.split('/').filter { it.isNotBlank() && it != "." }
        return if (cleaned.startsWith("/")) "/" + parts.joinToString("/") else "/data/" + parts.joinToString("/")
    }
}

/**
 * Runs [action] once with no failure to count its steps and see the good result, then once for each step with that
 * step failing (and once with every "is it there" answering "no"), each time on a fresh file system made by [setup].
 * Then once for each step with the process killed there ([FaultyFileSystem.dieAt]). After each faulty run, with the
 * faults off and what a next start finishes done ([finishInterruptedWrites]), [check] gets the file system, the files before the action, the files
 * after the good run, and the failed call (null for the blind run). The usual check is [assertNothingLost].
 */
internal suspend fun sweepFileFaults(
    setup: suspend (FaultyFileSystem) -> Unit,
    action: suspend (FaultyFileSystem) -> Unit,
    check: suspend (fs: FaultyFileSystem, before: Map<String, List<Byte>>, good: Map<String, List<Byte>>, failed: String?) -> Unit,
    /**
     * Files a save that said it failed may have changed because nothing reads them unless the save's last step names
     * them (a store's entries its manifest lists). Each use says why.
     */
    readOnlyOnceNamed: (String) -> Boolean = { false },
) {
    val reference = FaultyFileSystem()
    setup(reference)
    val before = reference.snapshot()
    reference.resetCounting()
    action(reference)
    val total = reference.steps
    val good = reference.snapshot()
    check(total > 0) { "the action made no file call" }
    for (n in 1..total + 1) {
        val fs = FaultyFileSystem()
        setup(fs)
        fs.resetCounting(failAt = if (n <= total) n else null)
        fs.blindLookups = n > total
        val reported = try {
            action(fs)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // A failed save may report the failure; what matters is what it left.
            false
        }
        val failed = if (n <= total) fs.failed ?: "step $n (not reached)" else null
        val steps = fs.log.toList()
        fs.resetCounting()
        fs.blindLookups = false
        // A replace past its commit whose naming failed is said as a failure and finished by the next start (the
        // shared replace on a storage that cannot swap a file): an in-between state the answer does not tell yet
        // (recorded as a candidate for a typed answer). Only then may a save that said it failed have changed a file.
        val finishedLater = fs.writeJournalEntries().any { it.entry.state != WriteState.Writing }
        // As the next start does: what the write record says is unfinished is finished or removed.
        fs.finishInterruptedWrites()
        check(fs, before, good, failed)
        // A save that told of success keeps what it saved, also when a step after it (the record's removal) failed.
        // One that told of a failure changed nothing: a step after its commit (a cache removed, a last progress) can
        // no longer fail it.
        try {
            if (reported) assertWhatWasSavedStays(fs.snapshot(), before, good, failed)
            else if (!finishedLater) assertAFailedSaveChangedNothing(fs.snapshot(), before, good, failed, readOnlyOnceNamed)
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; the save's steps: $steps", failure)
        }
    }
    // The process killed at each step: what the next start finds must pass the same check.
    for (n in 1..total) {
        val fs = FaultyFileSystem()
        setup(fs)
        fs.resetCounting()
        fs.dieAt = n
        runUntilDeath { action(fs) }
        val died = "the process killed at " + (fs.failed ?: "step $n (not reached)")
        fs.restart()
        fs.finishInterruptedWrites()
        check(fs, before, good, died)
    }
}

/**
 * A save that said it failed left what was there as it was and published nothing under a name of its own: each file
 * there before has its bytes, and no name the good run made is there. A temporary file it could not remove may stay.
 */
internal fun assertAFailedSaveChangedNothing(
    after: Map<String, List<Byte>>,
    before: Map<String, List<Byte>>,
    good: Map<String, List<Byte>>,
    failed: String?,
    readOnlyOnceNamed: (String) -> Boolean = { false },
) {
    val changed = before.keys.filter { after[it] != before[it] && !readOnlyOnceNamed(it) }.map { "changed $it" }
    val made = (good.keys - before.keys).filter { after[it] != null && !readOnlyOnceNamed(it) }.map { "made $it" }
    val problems = changed + made
    if (problems.isNotEmpty()) throw AssertionError("the save said it failed with ${failed ?: "every lookup answering no"}: $problems")
}

/**
 * What a save that reported success wrote is there after the next start: each file the good run made or changed is
 * still under its name, or whole beside it. A save that said it saved and whose file the next start
 * then removed passed [assertNothingLost], which allows a new file to be missing.
 */
internal fun assertWhatWasSavedStays(
    after: Map<String, List<Byte>>,
    before: Map<String, List<Byte>>,
    good: Map<String, List<Byte>>,
    failed: String?,
) {
    val contents = after.values.toSet()
    // Under its name (its meaning is the sweep's own check: a run whose lookups failed may write other, valid bytes),
    // or whole beside it.
    val missing = good.filter { (path, written) -> before[path] != written && path !in after && written !in contents }.keys
    if (missing.isNotEmpty()) {
        throw AssertionError("the save reported success with ${failed ?: "every lookup answering no"}, but $missing is gone after the next start")
    }
}

/** A killed process: thrown by every call of a [FaultyFileSystem] from the step it dies at. */
internal class ProcessDied(call: String) : Error("the process was killed at $call")

/** Runs [action] until it ends or the process dies; whatever it reports, the files are what matters. */
internal suspend fun runUntilDeath(action: suspend () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        // A death, or a failure the death caused (code that wraps an Error); the files are checked after the restart.
    }
}

/**
 * Nothing that was there is lost or cut: every file is as it was before or as the good run left it, a file is gone only
 * where the good run removed it too, and a new file is one the good run made, a whole copy of one, or matches
 * [leftoverAllowed].
 */
internal fun assertNothingLost(
    after: Map<String, List<Byte>>,
    before: Map<String, List<Byte>>,
    good: Map<String, List<Byte>>,
    failed: String?,
    leftoverAllowed: (String) -> Boolean = { false },
) {
    val problems = ArrayList<String>()
    val goodContents = good.values.toSet()
    for (path in before.keys + good.keys + after.keys) {
        val now = after[path]
        val old = before[path]
        val new = good[path]
        when {
            now == null && old != null && new != null -> problems += "lost $path"
            now == null -> Unit
            now == old || now == new -> Unit
            // A whole copy of what the good run wrote, under another name (a lookup that failed sent it beside its own
            // file): a duplicate, not a loss.
            old == null && new == null -> if (now !in goodContents && !leftoverAllowed(path)) problems += "left $path"
            else -> problems += "cut or wrong $path (${now.size} bytes; before ${old?.size}, good ${new?.size})"
        }
    }
    if (problems.isNotEmpty()) throw AssertionError("with ${failed ?: "every lookup answering no"}: $problems")
}

/**
 * Runs [action] once undisturbed to count its steps and see the good result, then once for each step that takes a free
 * name, with another app making a file under that name just before (see [FaultyFileSystem.takeNameAt]). After each run
 * [check] gets the file system, the files before, the files after the good run, and the path another app took.
 * Returns how many runs another app took a name in. The usual check is [assertTheirsKeptAndNothingLost].
 */
internal suspend fun sweepNameTaking(
    setup: suspend (FaultyFileSystem) -> Unit,
    action: suspend (FaultyFileSystem) -> Unit,
    check: suspend (fs: FaultyFileSystem, before: Map<String, List<Byte>>, good: Map<String, List<Byte>>, taken: String) -> Unit,
): Int {
    val reference = FaultyFileSystem()
    setup(reference)
    val before = reference.snapshot()
    reference.resetCounting()
    action(reference)
    val total = reference.steps
    val good = reference.snapshot()
    var runs = 0
    for (n in 1..total) {
        val fs = FaultyFileSystem()
        setup(fs)
        fs.resetCounting(takeNameAt = n)
        try {
            action(fs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // A save that finds every name taken may fail; what matters is what it left.
        }
        val taken = fs.takenByAnother ?: continue
        runs++
        val log = fs.log.toList()
        fs.resetCounting()
        try {
            check(fs, before, good, taken)
        } catch (failure: AssertionError) {
            throw AssertionError("another app took $taken; steps: $log", failure)
        }
    }
    return runs
}

/**
 * Another app's file is as it made it, and nothing of ours is lost or cut: each earlier file is as before or as the
 * good run left it (or the good run changed it and what it wrote is whole somewhere), and each file of ours is one that
 * was there before or one the good run wrote, whole. With [savedRequired], what the good run wrote is whole somewhere.
 */
internal fun assertTheirsKeptAndNothingLost(
    after: Map<String, List<Byte>>,
    before: Map<String, List<Byte>>,
    good: Map<String, List<Byte>>,
    taken: String,
    theirs: ByteArray,
    savedRequired: Boolean = true,
    leftoverAllowed: (String) -> Boolean = { false },
) {
    val problems = ArrayList<String>()
    if (after[taken] != theirs.toList()) problems += "the other app's $taken is now ${after[taken]?.size} bytes"
    val ours = after - taken
    val oursContents = ours.values.toSet()
    for ((path, old) in before) {
        val now = ours[path]
        val new = good[path]
        when {
            now == old || (now != null && now == new) -> Unit
            new != old && (new == null || new in oursContents) -> Unit
            else -> problems += "lost or changed $path"
        }
    }
    val knownContents = before.values.toSet() + good.values.toSet()
    for ((path, now) in ours) {
        if (now !in knownContents && !leftoverAllowed(path)) problems += "cut or strange $path (${now.size} bytes)"
    }
    if (savedRequired) {
        for ((path, written) in good) {
            if (before[path] != written && written !in oursContents) problems += "what the save wrote to $path is nowhere"
        }
    }
    if (problems.isNotEmpty()) throw AssertionError(problems.joinToString("; "))
}

/**
 * Runs [action] once undisturbed to count its steps, then once for each step that makes a file
 * ([FaultyFileSystem.writeIntoNewFile]) with another app replacing that file under its name right after it was made.
 * After each such run [check] gets the file system, the files before, the files after the good run, and the path another
 * app took. Returns how many runs a file was swapped in. The usual check is [assertTheirsKeptAndNothingLost] (with
 * savedRequired = false: what our save wrote went into the file it made, which is no longer under a name).
 */
internal suspend fun sweepMadeFileSwaps(
    setup: suspend (FaultyFileSystem) -> Unit,
    action: suspend (FaultyFileSystem) -> Unit,
    check: suspend (fs: FaultyFileSystem, before: Map<String, List<Byte>>, good: Map<String, List<Byte>>, taken: String) -> Unit,
): Int {
    val reference = FaultyFileSystem()
    setup(reference)
    val before = reference.snapshot()
    reference.resetCounting()
    action(reference)
    val total = reference.steps
    val good = reference.snapshot()
    var runs = 0
    for (n in 1..total) {
        val fs = FaultyFileSystem()
        setup(fs)
        fs.resetCounting(swapAfterMadeAt = n)
        try {
            action(fs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // What matters is what it left.
        }
        val taken = fs.takenByAnother ?: continue
        runs++
        val log = fs.log.toList()
        fs.resetCounting()
        fs.finishInterruptedWrites()
        try {
            check(fs, before, good, taken)
        } catch (failure: AssertionError) {
            throw AssertionError("another app replaced $taken after it was made; steps: $log", failure)
        }
    }
    return runs
}
