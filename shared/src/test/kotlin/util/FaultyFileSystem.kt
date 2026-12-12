package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.CancellationException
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
 */
internal class FaultyFileSystem : WholeReadFileSystemDefaults {
    private val files = LinkedHashMap<String, ByteArray>()
    private val directories = linkedSetOf("/")

    /** The step that fails (1 = the first call), or null for none. */
    var failAt: Int? = null
    var blindLookups = false
    var steps = 0
        private set
    /** Each step's call, for a failing test's message. */
    val log = ArrayList<String>()
    /** The call that was made to fail, if one was. */
    var failed: String? = null
        private set

    fun resetCounting(failAt: Int? = null) {
        steps = 0
        log.clear()
        failed = null
        this.failAt = failAt
    }

    /** Every file and its bytes now (paths from the root, as `/a/b`). */
    fun snapshot(): Map<String, List<Byte>> = synchronized(this) { files.mapValues { it.value.toList() } }

    private fun step(call: String): Boolean = synchronized(this) {
        steps += 1
        log += "$steps $call"
        val fail = steps == failAt
        if (fail) failed = "$steps $call"
        fail
    }

    private fun injected(call: String) = IOException("injected failure at $call")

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
        return Result.success(Unit)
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
            if (files.remove(p) == null && p in directories && files.keys.none { it.startsWith("$p/") }) directories.remove(p)
        }
        return Result.success(Unit)
    }

    override suspend fun deleteRecursively(path: String): Result<Unit> {
        val p = normalize(path)
        if (step("deleteRecursively $path")) return Result.failure(injected("deleteRecursively $path"))
        synchronized(this) {
            files.remove(p)
            files.keys.removeAll { it.startsWith("$p/") }
            directories.removeAll { it == p || it.startsWith("$p/") }
        }
        return Result.success(Unit)
    }

    override suspend fun exists(path: String): Boolean {
        val p = normalize(path)
        if (step("exists $path") || blindLookups) return false
        return synchronized(this) { p in files || p in directories }
    }

    override suspend fun getFileSize(path: String): Long {
        val p = normalize(path)
        if (step("getFileSize $path")) return 0L
        return synchronized(this) { files[p]?.size?.toLong() ?: 0L }
    }

    override suspend fun listFiles(directory: String): List<String> {
        val d = normalize(directory)
        if (step("listFiles $directory")) return emptyList()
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
        else write("writeBytes(tree) $relativePath", at(base, relativePath)) { it.write(bytes, 0, bytes.size) }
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

    override fun supportsAtomicReplace(base: SaveLocation): Boolean = base is SaveLocation.Path

    override suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String): Result<Unit> {
        val from = normalize(at(base, fromRelative))
        val to = normalize(at(base, toRelative))
        if (step("replaceAtomically $fromRelative -> $toRelative")) return Result.failure(injected("replaceAtomically"))
        return synchronized(this) {
            val bytes = files.remove(from) ?: return Result.failure(java.io.FileNotFoundException(fromRelative))
            files[to] = bytes
            Result.success(Unit)
        }
    }

    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<String?> {
        val from = normalize(at(base, fromRelative))
        val to = normalize(at(base, toRelative))
        if (step("renameIfAbsent $fromRelative -> $toRelative")) return Result.failure(injected("renameIfAbsent"))
        return synchronized(this) {
            if (to in files || to in directories) return Result.success(null)
            val bytes = files.remove(from) ?: return Result.failure(java.io.FileNotFoundException(fromRelative))
            files[to] = bytes
            Result.success(toRelative)
        }
    }

    // ---- inside ----

    private suspend fun guarded(call: String, action: () -> Unit): Result<Unit> {
        if (step(call)) return Result.failure(injected(call))
        synchronized(this) { action() }
        return Result.success(Unit)
    }

    private suspend fun swapIn(call: String, path: String, bytes: ByteArray): Result<Unit> {
        val p = normalize(path)
        if (step(call)) return Result.failure(injected(call))
        synchronized(this) { ensureParent(p); files[p] = bytes.copyOf() }
        return Result.success(Unit)
    }

    /** As on the devices: the file is emptied first and grows as it is written; a failure leaves what was written. */
    private suspend fun write(call: String, path: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> {
        val p = normalize(path)
        val fail = step(call)
        synchronized(this) { ensureParent(p); files[p] = ByteArray(0) }
        var given = 0L
        val sink = object : FileWriteSink {
            override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                require(offset >= 0 && length >= 0 && offset + length <= bytes.size)
                val keep = if (fail) (length / 2).coerceAtLeast(0) else length
                synchronized(this@FaultyFileSystem) { files[p] = (files[p] ?: ByteArray(0)) + bytes.copyOfRange(offset, offset + keep) }
                given += length
                if (fail) throw injected(call)
            }
        }
        return try {
            block(sink)
            if (fail) throw injected(call)
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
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
 * After each faulty run, with the faults off, [check] gets the file system, the files before the action, the files
 * after the good run, and the failed call (null for the blind run). The usual check is [assertNothingLost].
 */
internal suspend fun sweepFileFaults(
    setup: suspend (FaultyFileSystem) -> Unit,
    action: suspend (FaultyFileSystem) -> Unit,
    check: suspend (fs: FaultyFileSystem, before: Map<String, List<Byte>>, good: Map<String, List<Byte>>, failed: String?) -> Unit,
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
        try {
            action(fs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            // A failed save may report the failure; what matters is what it left.
        }
        val failed = if (n <= total) fs.failed ?: "step $n (not reached)" else null
        fs.resetCounting()
        fs.blindLookups = false
        check(fs, before, good, failed)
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
