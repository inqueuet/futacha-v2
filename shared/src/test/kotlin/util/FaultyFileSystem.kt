package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A file system for the tests that behaves as the devices do when things go wrong, so every save path can be tried
 * against each failure in turn ([sweepFileFaults]).
 *
 * Writes behave as on the devices: `writeBytes`/`writeString` of a path (and of a [SaveLocation.Path]) write
 * elsewhere and swap in, so a failed one leaves the old file; a streamed write, and every write to a chosen folder
 * ([SaveLocation.TreeUri]), empties the file first and grows it, so a failed one leaves a cut file. One step (every
 * call is a step, counted from 1) can be made to fail:
 * - a write in place keeps part of what it was given ([cut]: a byte, half, all but a byte), then fails; a swapped-in
 *   write changes nothing;
 * - a delete of a whole tree has removed half of its files ([cutDelete]) when it fails;
 * - a delete of one file, a rename, replace, directory creation or read fails and changes nothing;
 * - "is it there" answers "no" (as a provider that cannot tell answers), a listing answers "empty", a size 0.
 * [blindLookups] makes every "is it there" answer "no" without counting as the fault.
 * Two more faults are not a plain failure: a call that does its work and answers a failure all the same ([failAfterAt],
 * a provider that timed out after it worked), and a rename a provider ends under another name ([otherNameAt]). What was
 * put into a run is counted by kind ([faultsMade]): a sweep whose fault was never made tried nothing.
 * Renames refuse a name that is taken, as on the devices ([renameIfAbsent]). FileSystemContractTest runs the same calls
 * on this one, the other fakes and the real one.
 *
 * The process can be killed at one step ([dieAt]): a write in place or a delete of a tree is cut as above, any other
 * call does nothing, and from then on every call throws [ProcessDied] without touching the files - the
 * clean-ups in catch and finally run, as they would not on a device, but they cannot change anything. [restart] then
 * gives the files to the next start of the app.
 */
internal class FaultyFileSystem : WholeReadFileSystemDefaults {
    private val files = LinkedHashMap<String, ByteArray>()
    private val directories = linkedSetOf("/")

    /** The step that fails (1 = the first call), or null for none. */
    var failAt: Int? = null
    /** A second step that fails in the same run (a clean-up the first failure started), or null for none. */
    var failAlsoAt: Int? = null
    /** The step whose call does its work and then answers a failure, or null for none. */
    var failAfterAt: Int? = null
    /** The step whose rename a chosen folder's provider ends under a name of its own choosing, or null for none. */
    var otherNameAt: Int? = null

    /** How much of the bytes it is given a write in place that fails (or dies) keeps. */
    enum class Cut {
        OneByte, Half, AllButOne;

        fun of(length: Int): Int = when (this) {
            OneByte -> 1
            Half -> length / 2
            AllButOne -> length - 1
        }.coerceIn(0, (length - 1).coerceAtLeast(0))
    }
    var cut = Cut.Half

    /** Which half of a tree's files a delete that fails (or dies) half way has removed: which goes first is not said. */
    enum class CutDelete { TheFirst, TheLast }
    var cutDelete = CutDelete.TheFirst

    /** The kinds of fault made in this run, and how often each. */
    enum class Kind { Failed, CutOneByte, CutHalf, CutAllButOne, TreeCutFirst, TreeCutLast, FailedAfter, OtherName }
    val faultsMade: MutableMap<Kind, Int> = java.util.EnumMap(Kind::class.java)

    private fun made(kind: Kind) = synchronized(this) { val _ = faultsMade.merge(kind, 1, Int::plus) }

    private fun madeCut() = made(when (cut) {
        Cut.OneByte -> Kind.CutOneByte
        Cut.Half -> Kind.CutHalf
        Cut.AllButOne -> Kind.CutAllButOne
    })

    /** The step at which the process is killed, or null for none (see the class notes). */
    var dieAt: Int? = null
    /** Whether the process was killed: every call throws [ProcessDied] until [restart]. */
    var dead = false
        private set
    var blindLookups = false
    var steps = 0
        private set

    /**
     * The step this thread's call was counted as. Calls run side by side (a ZIP's pictures are fetched four at a time):
     * asked of [steps], which another call may have moved on since, a fault hit the wrong call or none.
     */
    private val counted = ThreadLocal<Int>()
    private val own: Int get() = counted.get() ?: steps
    /** Each step's call, for a failing test's message. */
    val log: List<String> get() = synchronized(this) { lines.toList() }
    private val lines = ArrayList<String>()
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
        if (own == takeNameAt && p !in files && p !in directories) {
            ensureParent(p)
            files[p] = theirs.copyOf()
            owners[p] = Any()
            takenByAnother = p
            lines += "$own another app made $p"
        }
    }

    /**
     * Another app writes [editTo] under the path [editPath] (from the root), whatever is there, just before the step
     * [editAt]; null for none.
     */
    var editAt: Int? = null
    var editPath: String = ""
    var editTo: ByteArray = theirs
    /** Whether that edit was made in this run. */
    var edited = false
        private set

    /** What a storage keeps of a write in place that it answers as done ([silentAt]). */
    enum class Silent {
        Nothing, Half, OtherBytes;

        fun of(bytes: ByteArray): ByteArray = when (this) {
            Nothing -> ByteArray(0)
            Half -> bytes.copyOf(bytes.size / 2)
            OtherBytes -> ByteArray(bytes.size) { (bytes[it] + 1).toByte() }
        }
    }

    /** The step whose write in place is answered as done and keeps only [silent] of its bytes, or null for none. */
    var silentAt: Int? = null
    var silent = Silent.Half
    var silentlyCut = false
        private set

    /** The next start of the app: the files as the killed process left them, nothing failing. */
    fun restart() = synchronized(this) {
        dead = false
        dieAt = null
        resetCounting()
    }

    fun resetCounting(failAt: Int? = null, takeNameAt: Int? = null, swapAfterMadeAt: Int? = null) = synchronized(this) {
        cancelAt = null
        cancelLosesAnswer = false
        cancelJob = null
        cancelled = false
        failedOwnStep = false
        failedAgain = false
        failAlsoAt = null
        failAfterAt = null
        otherNameAt = null
        editAt = null
        edited = false
        silentAt = null
        silentlyCut = false
        faultsMade.clear()
        renamesByAProvider.clear()
        this.takeNameAt = takeNameAt
        this.swapAfterMadeAt = swapAfterMadeAt
        takenByAnother = null
        steps = 0
        counted.remove()
        lines.clear()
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
    /** Whether the step [failAlsoAt] was reached (and failed) in this run. */
    var failedAgain = false
        private set
    /** Whether the cancel was made in this run. */
    var cancelled = false
        private set

    private suspend fun step(call: String): Boolean {
        currentCoroutineContext().ensureActive()
        val fails = countStep(call)
        if (own == cancelAt && !cancelled) {
            cancelled = true
            synchronized(this) { lines += "$own the save was cancelled ${if (cancelLosesAnswer) "while" else "before"} $call" }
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
        val step = steps
        counted.set(step)
        if (step == editAt) {
            ensureParent(editPath)
            files[editPath] = editTo.copyOf()
            owners[editPath] = Any()
            edited = true
            lines += "$step another app wrote $editPath"
        }
        lines += "$step $call"
        val dies = step == dieAt
        if (step == failAt) failedOwnStep = true
        if (step == failAlsoAt) failedAgain = true
        val fail = step == failAt || step == failAlsoAt || dies
        if (step == failAfterAt) failed = "$step $call (which worked)"
        if (fail) failed = "$step $call"
        // A write in place or a delete of a tree does part of its work first; any other call dies before it does anything.
        if (dies && !endsPartWay(call)) {
            dead = true
            throw ProcessDied(call)
        }
        fail
    }

    /**
     * A call of another store the same work uses (a database), counted among this disk's steps so one sweep reaches it
     * too: true when it is the one to fail, [ProcessDied] when the process is dead or dies at it. A cancel at it is
     * seen by the caller when its blocking work returns, whether made or not.
     */
    fun stepOfAnotherStore(call: String): Boolean {
        val fails = countStep(call)
        if (own == cancelAt && !cancelled) {
            cancelled = true
            checkNotNull(cancelJob) { "a cancel needs the job to cancel" }.cancel()
        }
        return fails
    }

    private fun endsPartWay(call: String) = writesInPlace(call) || removesATree(call)

    /** Whether the step just counted is the one that does its work and answers a failure (asked right after [step]). */
    private fun failsAfter(): Boolean = synchronized(this) { own == failAfterAt }

    /** What a call that did its work answers: a failure when it is the one to ([failAfterAt]), else [value]. */
    private suspend fun <T> worked(call: String, failsAfter: Boolean, value: T): Result<T> {
        if (failsAfter) {
            made(Kind.FailedAfter)
            return answer(Result.failure(IOException("no answer to $call, which worked")))
        }
        return answer(Result.success(value))
    }

    /** The failure of the failing step; at the step the process dies at, the death. */
    private fun injected(call: String): IOException {
        if (dieAt != null && own == dieAt) {
            dead = true
            throw ProcessDied(call)
        }
        made(Kind.Failed)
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
            synchronized(this) { ensureParent(p); files[p] = (files[p] ?: ByteArray(0)) + bytes.copyOf(cut.of(bytes.size)) }
            madeCut()
            return Result.failure(injected("appendBytes $path"))
        }
        val failsAfter = failsAfter()
        synchronized(this) { ensureParent(p); files[p] = (files[p] ?: ByteArray(0)) + bytes }
        return worked("appendBytes $path", failsAfter, Unit)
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
        val failsAfter = failsAfter()
        synchronized(this) {
            // As File.delete: a folder that holds something is not removed.
            if (p !in files && children(p).isNotEmpty()) return Result.failure(IOException("$path is a folder that is not empty"))
            owners.remove(p)
            if (files.remove(p) == null) directories.remove(p)
        }
        return worked("delete $path", failsAfter, Unit)
    }

    override suspend fun deleteRecursively(path: String): Result<Unit> {
        val p = normalize(path)
        if (step("deleteRecursively $path")) {
            val gone = synchronized(this) {
                val tree = files.keys.filter { it.startsWith("$p/") }
                val half = if (cutDelete == CutDelete.TheFirst) tree.take(tree.size / 2) else tree.takeLast(tree.size / 2)
                half.onEach { files.remove(it); owners.remove(it) }
            }
            if (gone.isNotEmpty()) made(if (cutDelete == CutDelete.TheFirst) Kind.TreeCutFirst else Kind.TreeCutLast)
            return Result.failure(injected("deleteRecursively $path"))
        }
        val failsAfter = failsAfter()
        synchronized(this) {
            files.remove(p)
            files.keys.removeAll { it.startsWith("$p/") }
            owners.keys.removeAll { it == p || it.startsWith("$p/") }
            directories.removeAll { it == p || it.startsWith("$p/") }
        }
        return worked("deleteRecursively $path", failsAfter, Unit)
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
            if (own == swapAfterMadeAt) {
                files[p] = theirs.copyOf()
                owners[p] = Any()
                takenByAnother = p
                lines += "$own another app replaced $p"
            }
            doc
        }
        // A step of its own, which fails as any delete does: the write's failure is told all the same (as on the
        // devices), and the cut file stays under the name.
        suspend fun removeMade() = withContext(NonCancellable) {
            if (step("removeMade $relativePath")) {
                val _ = injected("removeMade $relativePath")
            } else {
                synchronized(this@FaultyFileSystem) { if (owners[p] === made) { files.remove(p); owners.remove(p) } }
            }
        }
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
        val failsAfter = failsAfter()
        if (!supportsAtomicReplace(base)) return Result.failure(UnsupportedOperationException("Atomic replace needs a file path location"))
        synchronized(this) {
            val bytes = files.remove(from) ?: return Result.failure(java.io.FileNotFoundException(fromRelative))
            files[to] = bytes
            moveOwner(from, to)
        }
        return worked("replaceAtomically $fromRelative -> $toRelative", failsAfter, Unit)
    }

    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> {
        val from = normalize(at(base, fromRelative))
        val to = normalize(at(base, toRelative))
        if (step("renameIfAbsent $fromRelative -> $toRelative")) return Result.failure(injected("renameIfAbsent"))
        val failsAfter = failsAfter()
        if (base is SaveLocation.TreeUri) synchronized(this) { renamesByAProvider += own }
        val another = base is SaveLocation.TreeUri && synchronized(this) { own == otherNameAt }
        if (parentOf(from) != parentOf(to)) return Result.failure(IllegalArgumentException("Rename must stay in the same directory"))
        anotherAppTakes(to)
        val given = synchronized(this) {
            // A provider looks for the file first; a path's rename is refused by the name first.
            if (base is SaveLocation.TreeUri && from !in files) return Result.failure(java.io.FileNotFoundException(fromRelative))
            if (to in files || to in directories) return Result.success(RenameOutcome.Taken)
            if (from !in files) return Result.failure(java.io.FileNotFoundException(fromRelative))
            // As a provider that settles a name in its own way ("name (1).zip") and says which it took.
            val name = if (another) freeNameBeside(toRelative.substringAfterLast('/'), parentOf(to)) else to.substringAfterLast('/')
            val at = "${parentOf(to)}/$name"
            files[at] = checkNotNull(files.remove(from))
            moveOwner(from, at)
            name
        }
        if (another) made(Kind.OtherName)
        return worked("renameIfAbsent $fromRelative -> $toRelative", failsAfter, RenameOutcome.Renamed(siblingSavedFilePath(toRelative, given)))
    }

    // ---- inside ----

    private fun parentOf(p: String) = p.substringBeforeLast('/', "")

    /** The steps that asked a provider for a rename: only it can settle on another name ([otherNameAt]). */
    val renamesByAProvider = HashSet<Int>()

    private fun freeNameBeside(name: String, folder: String): String {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return (1..99).map { "${name.substring(0, dot)} ($it)${name.substring(dot)}" }.first { "$folder/$it" !in files }
    }

    private suspend fun guarded(call: String, action: () -> Unit): Result<Unit> {
        if (step(call)) return Result.failure(injected(call))
        val failsAfter = failsAfter()
        synchronized(this) { action() }
        return worked(call, failsAfter, Unit)
    }

    private suspend fun swapIn(call: String, path: String, bytes: ByteArray): Result<Unit> {
        val p = normalize(path)
        if (step(call)) return Result.failure(injected(call))
        val failsAfter = failsAfter()
        synchronized(this) { ensureParent(p); files[p] = bytes.copyOf(); owners.remove(p) }
        return worked(call, failsAfter, Unit)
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
        val failsAfter = failsAfter()
        // Into the made file [doc] while it is under the name; once another app replaced it, into nothing.
        fun ours() = doc == null || owners[p] === doc
        synchronized(this) { if (ours()) { ensureParent(p); files[p] = ByteArray(0) } }
        var given = 0L
        // Whether this write is the step the process dies at, decided now: the block may make other calls before its
        // first byte (a copy says who its file is first), and a death judged by the step counted then became a plain
        // failure, so no sweep ever killed the process in the middle of such a write.
        val dies = synchronized(this) { own == dieAt }
        val silently = synchronized(this) { own == silentAt }
        fun ending(): Throwable = if (dies) {
            dead = true
            ProcessDied(call)
        } else {
            made(Kind.Failed)
            IOException("injected failure at $call")
        }
        val sink = object : FileWriteSink {
            override val identity: String? = identityOf(doc)
            override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (dead) throw ProcessDied(call)
                require(offset >= 0 && length >= 0 && offset + length <= bytes.size)
                val keep = if (fail) cut.of(length) else length
                synchronized(this@FaultyFileSystem) { if (ours()) files[p] = (files[p] ?: ByteArray(0)) + bytes.copyOfRange(offset, offset + keep) }
                given += length
                if (fail) {
                    madeCut()
                    throw ending()
                }
            }
        }
        return try {
            block(sink)
            if (fail) throw ending()
            if (silently) synchronized(this) {
                if (ours()) files[p] = silent.of(files[p] ?: ByteArray(0))
                silentlyCut = true
            }
            worked(call, failsAfter, Unit)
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

/** Whether [call] (a line of [FaultyFileSystem.log], its number left out) writes into the file itself, so it can be cut. */
internal fun writesInPlace(call: String) =
    call.startsWith("writeByteStream ") || call.startsWith("writeBytes(tree) ") || call.startsWith("appendBytes ")

/** Whether [call] removes a whole tree, so it can be cut half way. */
internal fun removesATree(call: String) = call.startsWith("deleteRecursively ")

/** The ways [sweepFileFaults] disturbs one step of a save. */
internal enum class StepFault {
    /** The step fails; a write in place or a delete of a tree is cut, in each way the fake can cut it. */
    Fails,

    /** The process is killed there, cut in the same ways. */
    Dies,

    /** The step does its work and answers a failure ([FaultyFileSystem.failAfterAt]). */
    FailsAfterItWorked,

    /** A chosen folder's provider ends the rename under another name ([FaultyFileSystem.otherNameAt]). */
    GivesAnotherName,
}

/** One disturbed run: the step, the way, and how a cut there falls. */
private class DisturbedRun(
    val step: Int,
    val fault: StepFault,
    val cut: FaultyFileSystem.Cut = FaultyFileSystem.Cut.Half,
    val cutDelete: FaultyFileSystem.CutDelete = FaultyFileSystem.CutDelete.TheFirst,
) {
    fun on(fs: FaultyFileSystem) {
        fs.resetCounting(failAt = step.takeIf { fault == StepFault.Fails })
        fs.cut = cut
        fs.cutDelete = cutDelete
        when (fault) {
            StepFault.Fails -> Unit
            StepFault.Dies -> fs.dieAt = step
            StepFault.FailsAfterItWorked -> fs.failAfterAt = step
            StepFault.GivesAnotherName -> fs.otherNameAt = step
        }
    }

    fun wasMade(fs: FaultyFileSystem): Boolean = when (fault) {
        StepFault.Fails -> fs.failedOwnStep
        StepFault.Dies -> fs.dead
        StepFault.FailsAfterItWorked -> FaultyFileSystem.Kind.FailedAfter in fs.faultsMade
        StepFault.GivesAnotherName -> FaultyFileSystem.Kind.OtherName in fs.faultsMade
    }
}

/** The runs that disturb the steps of a good run ([steps], its log) in [faults]. */
private fun disturbedRuns(steps: List<String>, renamesByAProvider: Set<Int>, faults: Set<StepFault>): List<DisturbedRun> = steps.flatMap { line ->
    val step = line.substringBefore(' ').toInt()
    val call = line.substringAfter(' ')
    faults.flatMap { fault ->
        when (fault) {
            StepFault.Fails, StepFault.Dies -> when {
                writesInPlace(call) -> FaultyFileSystem.Cut.entries.map { DisturbedRun(step, fault, cut = it) }
                removesATree(call) -> FaultyFileSystem.CutDelete.entries.map { DisturbedRun(step, fault, cutDelete = it) }
                else -> listOf(DisturbedRun(step, fault))
            }
            // Only a call that changes something can have worked and answer a failure; a failed read is Fails.
            StepFault.FailsAfterItWorked -> if (changesFiles(call)) listOf(DisturbedRun(step, fault)) else emptyList()
            StepFault.GivesAnotherName -> if (step in renamesByAProvider) listOf(DisturbedRun(step, fault)) else emptyList()
        }
    }
}

private val changingCalls = listOf(
    "createDirectory ", "writeBytes", "writeByteStream ", "appendBytes ", "delete ", "deleteRecursively ", "replaceAtomically ", "renameIfAbsent ",
)

private fun changesFiles(call: String) = changingCalls.any(call::startsWith)

/**
 * Runs [action] once with no failure to count its steps and see the good result, then once for each step disturbed in
 * each way of [faults] (and once with every "is it there" answering "no"), each time on a fresh file system made by
 * [setup]. After each disturbed run, with the faults off and what a next start finishes done
 * ([finishInterruptedWrites]), [check] gets the file system, the files before the action, the files after the good
 * run, and the disturbed call (null for the blind run). The usual check is [assertNothingLost]. Fails when a step was
 * not disturbed as asked, so no way passes having tried nothing.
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
    faults: Set<StepFault> = StepFault.entries.toSet(),
) {
    val reference = FaultyFileSystem()
    setup(reference)
    val before = reference.snapshot()
    reference.resetCounting()
    action(reference)
    val total = reference.steps
    val good = reference.snapshot()
    check(total > 0) { "the action made no file call" }
    val runs = disturbedRuns(reference.log.toList(), reference.renamesByAProvider.toSet(), faults)
    // A lying provider's lookups count as no step (see [FaultyFileSystem.blindLookups]).
    for (run in runs.filter { it.fault != StepFault.Dies } + listOf(null)) {
        val fs = FaultyFileSystem()
        setup(fs)
        if (run != null) run.on(fs) else fs.resetCounting()
        fs.blindLookups = run == null
        val reported = try {
            action(fs)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // A failed save may report the failure; what matters is what it left.
            false
        }
        val steps = fs.log.toList()
        check(run == null || run.wasMade(fs)) { "step ${run?.step} was not disturbed by ${run?.fault}; the save's steps: $steps" }
        val failed = if (run == null) null else fs.failed ?: "${run.fault} at step ${run.step}"
        fs.resetCounting()
        fs.blindLookups = false
        // A replace past its commit whose naming failed is said as a failure and finished by the next start (the
        // shared replace on a storage that cannot swap a file): an in-between state the answer does not tell yet
        // (recorded as a candidate for a typed answer). Only then may a save that said it failed have changed a file.
        val finishedLater = fs.writeJournalEntries().any { it.entry.state != WriteState.Writing }
        // As the next start does: what the write record says is unfinished is finished or removed.
        fs.finishInterruptedWrites()
        try {
            check(fs, before, good, failed)
            // A save that told of success keeps what it saved, also when a step after it (the record's removal) failed.
            // One that told of a failure changed nothing: a step after its commit (a cache removed, a last progress) can
            // no longer fail it. When the commit itself worked and answered a failure the save cannot know: not asked.
            if (reported) assertWhatWasSavedStays(fs.snapshot(), before, good, failed)
            else if (!finishedLater && run?.fault != StepFault.FailsAfterItWorked) {
                assertAFailedSaveChangedNothing(fs.snapshot(), before, good, failed, readOnlyOnceNamed)
            }
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; the save's steps: $steps", failure)
        }
    }
    // The process killed at each step: what the next start finds must pass the same check.
    for (run in runs.filter { it.fault == StepFault.Dies }) {
        val fs = FaultyFileSystem()
        setup(fs)
        run.on(fs)
        runUntilDeath { action(fs) }
        check(run.wasMade(fs)) { "the process did not die at step ${run.step}; the save's steps: ${fs.log}" }
        val died = "the process killed at " + fs.failed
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
 * Returns how many runs another app took a name in, and fails when it was none: only an action said to take no free name
 * ([takesAName] false: a file of the app's own folder is swapped in one step) may have none, and must.
 * The usual check is [assertTheirsKeptAndNothingLost].
 */
@IgnorableReturnValue // the count is checked here
internal suspend fun sweepNameTaking(
    takesAName: Boolean = true,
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
    // A sweep that tried nothing fails by itself: a caller that dropped the count passed with no run at all.
    if (takesAName) kotlin.check(runs > 0) { "another app took a name in no run of $total steps" }
    else kotlin.check(runs == 0) { "a free name was taken in $runs runs: say so (takesAName)" }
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
    // A replace that swaps its file in makes none this way: there is nothing for the other app to swap there.
    val making = reference.log.count { it.substringAfter(' ').startsWith("createNewFile ") }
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
    kotlin.check(runs >= making) { "$making files were made in the good run, and another app replaced one in $runs runs only" }
    return runs
}
