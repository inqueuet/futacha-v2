package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No disk, no SharedPreferences commit, no PackageManager or Keystore, no runBlocking, no network, no WorkManager or
 * SimpleCache and no database close while a lock is held (CLAUDE.md): `synchronized`, `@Synchronized`, a Mutex's or a
 * ReentrantLock's `withLock`, and an explicit `lock()`. A call to a function of the same file that does such work counts
 * as the work itself (one step).
 *
 * The places that do so today are in [known], each with its function: the count may only go down, and a place that
 * goes is taken off the table; a new place fails, also when another one went at the same time (the same count with a
 * place swapped). Work that must keep an order goes onto a WorkQueue instead (docs/work-queue-design-2026-12-14.md);
 * the schedule of the moves is in docs/android-fix-progress-2026-12-14.md.
 */
class LockIoArchitectureTest {
    private val files get() = ProductionCode.files

    @Test fun theLocksAreFound() {
        val counts = files.map { lockRegions(blankCommentsAndStrings(it.text)) }.flatten().groupingBy { it.kind }.eachCount()
        assertTrue("locks found: $counts", (counts["synchronized"] ?: 0) > 50 && (counts["withLock"] ?: 0) > 50)
    }

    @Test fun noNewPlaceDoesWorkThatWaitsWhileHoldingALock() {
        val found = files.flatMap { f -> findings(f.nameWithExtension, f.text) }.toSortedSet()
        val added = found - known
        val gone = known - found
        assertEquals(
            "places doing I/O under a lock: new ones (move the work out of the lock or onto a WorkQueue) and ones gone " +
                "(take them off the table)",
            "new=$emptySet gone=$emptySet",
            "new=$added gone=$gone",
        )
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            class Store {
                private val lock = Any()
                fun save(text: String) = synchronized(lock) { file.writeText(text) }
                @Synchronized fun read(): String = load()
                private fun load(): String = file.readText()
                suspend fun later() = mutex.withLock { prefs.edit().putString("k", "v").commit() }
                fun fine() = synchronized(lock) { count++ }
                fun <T> once(lock: Any, filterNew: (List<T>) -> List<T>) = synchronized(lock) { filterNew(emptyList()) }
                fun next(context: Context) = synchronized(lock) { prefs.edit(commit = true) { putInt("k", 1) } }
            }
        """.trimIndent()
        assertEquals(
            setOf("Earlier.kt:save:disk", "Earlier.kt:read:disk", "Earlier.kt:later:commit", "Earlier.kt:once:passedWork", "Earlier.kt:next:commit"),
            findings("Earlier.kt", earlier).toSet(),
        )
    }

    /**
     * A monitor (`synchronized`, `@Synchronized`) holds a thread, and every other thread that wants it waits on that
     * thread: none of them may wait on a SharedPreferences file (opening one reads it from disk; a commit writes it) or on
     * a runBlocking, counted one call deep in the same file as above, and with no table of allowed places. Each kind is
     * looked for on its own, so one hidden behind another kind of work found first is seen too.
     */
    /** The forms that hid lock regions and disk work until 2026-12-21 (the image hash, the favourites, the media cache). */
    @Test fun theRuleReadsTypedAndCallArgumentLocksAndTheDiskCache() {
        val earlier = """
            class Media {
                suspend fun hash(url: String) = requestLock.mutex.withLock<Any> { httpClient.get(url) }
                suspend fun keep(id: String) = work.withLock(folderOf(id)) { ThreadSaveService(httpClient, fileSystem).saveThread(id) }
                suspend fun clear() = mutex.withLock { disk.clear() }
                suspend fun release() = mutex.withLock { snapshot.close() }
                suspend fun later(id: String) = mutex.withLock { scope.launch { } ; count++ }
            }
        """.trimIndent()
        assertEquals(
            setOf("Media.kt:hash:network", "Media.kt:keep:disk", "Media.kt:clear:disk", "Media.kt:release:disk"),
            findings("Media.kt", earlier).toSet(),
        )
    }

    @Test fun theRuleSeesWorkRunThroughAFunctionProperty() {
        val earlier = """
            object Keep {
                @Volatile private var enqueue: ((onResult: (Throwable?) -> Unit) -> Unit)? = null
                private val run: suspend (Int) -> Unit = {}
                @Synchronized fun ended(failure: Throwable?) { if (failure != null) register() }
                private fun register() { val enqueue = enqueue ?: return; enqueue { } }
                fun direct() = synchronized(this) { enqueue?.invoke { } }
                suspend fun queued() = mutex.withLock { run(1) }
                fun fine() = synchronized(this) { count++ }
                fun outside() { val retry = synchronized(this) { count > 0 }; if (retry) register() }
            }
        """.trimIndent()
        assertEquals(
            setOf("Earlier.kt:ended:propertyWork", "Earlier.kt:direct:propertyWork", "Earlier.kt:queued:propertyWork"),
            findings("Earlier.kt", earlier).toSet(),
        )
    }

    @Test fun noMonitorHoldsAPreferencesFileOrARunBlocking() {
        val found = files.flatMap { f -> monitorFindings(f.nameWithExtension, f.text) }.toSortedSet()
        assertEquals("monitors waiting on a SharedPreferences file or a runBlocking (move the work onto a WorkQueue)", emptySet, found)
    }

    @Test fun theMonitorRuleFindsTheEarlierCode() {
        val earlier = """
            object Ids {
                private val lock = Any()
                fun next(context: Context): Int = synchronized(lock) {
                    val prefs = context.getSharedPreferences("ids", 0)
                    prefs.edit(commit = true) { putInt("k", 1) }
                    1
                }
                fun hidden(): Boolean = synchronized(lock) { file.readText(); appLockSet() }
                private fun appLockSet() = runBlocking { true }
                @Synchronized fun save() { prefs.edit().putInt("k", 1).commit() }
                fun typed() = synchronized(lock) { prefs.commitEdits { putInt("k", 1) } }
                suspend fun queued() = mutex.withLock { count++ }
                fun fine() = synchronized(lock) { count++ }
            }
        """.trimIndent()
        assertEquals(
            setOf("Earlier.kt:next:commit", "Earlier.kt:hidden:runBlocking", "Earlier.kt:save:commit", "Earlier.kt:typed:commit"),
            monitorFindings("Earlier.kt", earlier).toSet(),
        )
    }

    /** "file:function:kind" for each monitor that waits on a preferences file or a runBlocking, itself or one call deep. */
    private fun monitorFindings(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        val kinds = listOf("commit", "runBlocking")
        val helpers = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code).mapNotNull { m ->
            val bodyStart = code.indexOfAny(charArrayOf('{', '='), code.indexOf(')', m.range.last)).takeIf { it >= 0 } ?: return@mapNotNull null
            val end = if (code[bodyStart] == '{') close(code, bodyStart) else expressionEnd(code, bodyStart)
            val body = code.substring(bodyStart, end)
            m.groupValues[1] to kinds.filter { work.getValue(it).containsMatchIn(body) }
        }.filter { it.second.isNotEmpty() }.toList()
        return lockRegions(code).filter { it.kind == "synchronized" || it.kind == "@Synchronized" }.flatMap { region ->
            val body = code.substring(region.start, minOf(region.end + 1, code.length))
            val owner = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code.substring(0, region.start + 1))
                .lastOrNull()?.groupValues?.get(1) ?: "<top>"
            val direct = kinds.filter { work.getValue(it).containsMatchIn(body) }
            val deep = helpers.filter { (fn, _) -> Regex("""(?<![\w.])$fn\s*\(""").containsMatchIn(body) }.flatMap { it.second }
            (direct + deep).distinct().map { "$name:$owner:$it" }
        }.distinct()
    }

    private data class Region(val kind: String, val start: Int, val end: Int)

    private val emptySet = emptySet<String>()

    /** Work that waits on something outside the process's memory, by kind. */
    private val work = linkedMapOf(
        "disk" to Regex(
            """\b(File\(|FileInputStream|FileOutputStream|RandomAccessFile|Files\.|readText\(|writeText\(|readBytes\(|""" +
                """writeBytes\(|appendText\(|appendBytes\(|renameTo\(|mkdirs\(|listFiles\(|createNewFile\(|readTextWithin\(|""" +
                """replaceStoredFile|readStoredFile|deleteStoredFile|moveStoredFile|fileSystem\.|AtomicFile|""" +
                // Coil's disk cache and the handles it opens (the original-media store cleared and closed them under its
                // lock unseen), and a file system handed to a part that writes with it (a thread save under a lock).
                """\.openSnapshot\(|\.openEditor\(|\.commitAndOpenSnapshot\(|\bdisk\.(?:clear|remove)\(|""" +
                """\b(?:snapshot|handle|editor)\.close\(\)|\b\w+Service\([^()]*\bfileSystem\b)"""
        ),
        // commitEdits and writeHeldValues are the commit's part (PreferencesCommit.kt): they write the file too.
        "commit" to Regex("""\.commit\(\)|\bedit\(\s*commit\s*=\s*true|\bgetSharedPreferences\(|\bcommitEdits\s*[({]|\bwriteHeldValues\("""),
        "packageManager" to Regex(
            """\bpackageManager\b|getPackageInfo\(|getApplicationInfo\(|setComponentEnabledSetting|SplitCompat\.|installedModules"""
        ),
        "keystore" to Regex("""\bKeyStore\b|\bCipher\.getInstance|\bKeyGenerator\b"""),
        "runBlocking" to Regex("""\brunBlocking\b"""),
        "network" to Regex("""\bnewCall\(|openConnection\(|\bHttpURLConnection\b|\bhttpClient\.|\.execute\(\)"""),
        "workManager" to Regex("""\bWorkManager\b"""),
        "simpleCache" to Regex("""\bSimpleCache\b"""),
        "databaseClose" to Regex("""\b(db|database|openHelper|helper|connection)\??\.close\(\)"""),
    )

    private fun lockRegions(code: String): List<Region> {
        val regions = mutableListOf<Region>()
        // withLockWithin and withLockIfHad (WaitedLocks) hold the lock for their block like withLock; their arguments may
        // hold a lambda, so they are matched up to the block's own brace.
        Regex("""\.withLock(Within|IfHad)\s*\(""").findAll(code).forEach { m ->
            val arguments = close(code, m.range.last, '(', ')')
            val open = code.indexOf('{', arguments).takeIf { it >= 0 && code.substring(arguments + 1, it).isBlank() } ?: return@forEach
            regions += Region("withLock", open, close(code, open))
        }
        // A type argument (`withLock<Any> {`) and an argument holding calls (`withLock(folderOf(id)) {`) hid two lock
        // regions that held the network (the image hash, the favourite pictures): the arguments are matched to their
        // closing bracket.
        Regex("""(?<![\w.])synchronized\s*\(|\.withLock\s*(?:<[^<>{}]*>)?\s*[({]""").findAll(code).forEach { m ->
            val afterArguments = if (code[m.range.last] == '(') close(code, m.range.last, '(', ')') + 1 else m.range.last
            val open = code.indexOf('{', afterArguments).takeIf { it >= 0 && code.substring(afterArguments, it).isBlank() } ?: return@forEach
            regions += Region(if (m.value.startsWith("synchronized")) "synchronized" else "withLock", open, close(code, open))
        }
        Regex("""@Synchronized\b[\s\S]*?\bfun\b""").findAll(code).forEach { m ->
            val body = code.indexOfAny(charArrayOf('{', '='), code.indexOf(')', m.range.last)).takeIf { it >= 0 } ?: return@forEach
            val end = if (code[body] == '{') close(code, body) else code.indexOf('\n', body).let { if (it < 0) code.length else it }
            regions += Region("@Synchronized", body, end)
        }
        Regex("""\.lock\(\)""").findAll(code).forEach { m ->
            val end = code.indexOf(".unlock()", m.range.last).takeIf { it >= 0 } ?: return@forEach
            regions += Region("lock", m.range.last, end)
        }
        return regions
    }

    private fun close(code: String, open: Int, opening: Char = '{', closing: Char = '}'): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { opening -> depth++; closing -> if (--depth == 0) return i }
        }
        return code.length
    }

    /** The functions of the file (name to body) that do such work themselves. */
    private fun workingFunctions(code: String): Map<String, String> {
        val properties = functionProperties(code)
        return Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code).mapNotNull { m ->
            val bodyStart = code.indexOfAny(charArrayOf('{', '='), code.indexOf(')', m.range.last)).takeIf { it >= 0 } ?: return@mapNotNull null
            val end = if (code[bodyStart] == '{') close(code, bodyStart) else expressionEnd(code, bodyStart)
            val body = code.substring(bodyStart, end)
            (work.entries.firstOrNull { it.value.containsMatchIn(body) }?.key ?: "propertyWork".takeIf { invokesAny(body, properties) })
                ?.let { m.groupValues[1] to it }
        }.toMap()
    }

    /**
     * The properties of a function type declared in [code] (`val run: (Int) -> Unit`, `var enqueue: ((T) -> Unit)? = null`):
     * what they run is set elsewhere, which a text cannot see, as with work passed in (2026-12-15: a registration of a
     * WorkManager job ran under a lock through such a property, and the rule did not see it).
     */
    private fun functionProperties(code: String): Set<String> =
        Regex("""\b(?:val|var)\s+(\w+)\s*:\s*([^=\n]*)""").findAll(code).filter { m ->
            val name = m.groupValues[1]
            val type = m.groupValues[2].trim().removeSuffix(",").trim()
            "->" in type && (type.startsWith("(") || type.startsWith("suspend")) &&
                // Not counted: a clock (`() -> Long`, the code's one form of a time source and of a random wait), and a
                // test's hook (`…ForTest`, which does nothing outside tests).
                type != "() -> Long" && !name.endsWith("ForTest")
        }.map { it.groupValues[1] }.toSet()

    /** Whether [body] invokes one of [names], directly, with `invoke`, or through a local copy (`val e = name ?: return`). */
    private fun invokesAny(body: String, names: Set<String>): Boolean {
        if (names.isEmpty()) return false
        val copies = names.flatMap { n -> Regex("""\bval\s+(\w+)\s*=\s*(?:this\.)?$n\b""").findAll(body).map { it.groupValues[1] } }
        return (names + copies).any { n -> Regex("""(?<![\w.])(?:this\.)?$n\s*(?:\??\.invoke)?\s*[({]""").containsMatchIn(body) }
    }

    /** "file:function:kind" for each lock region doing work, the function being the one the region is in. */
    private fun findings(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        val helpers = workingFunctions(code)
        val properties = functionProperties(code)
        return lockRegions(code).mapNotNull { region ->
            val body = code.substring(region.start, minOf(region.end + 1, code.length))
            val ownerMatch = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code.substring(0, region.start + 1)).lastOrNull()
            val owner = ownerMatch?.groupValues?.get(1) ?: "<top>"
            // Work the caller passes in (a parameter of a function type) runs under the lock too: what it does is the
            // caller's, which a text cannot see, so the place is listed as such.
            val passed = ownerMatch?.let { m ->
                val open = code.indexOf('(', m.range.last)
                val params = code.substring(open, close(code, open, '(', ')'))
                Regex("""(\w+)\s*:\s*(?:suspend\s*)?\([^()]*\)\s*->""").findAll(params).map { it.groupValues[1] }.toList()
            }.orEmpty()
            val calledHelpers = helpers.entries.filter { (fn, _) -> Regex("""(?<![\w.])$fn\s*\(""").containsMatchIn(body) }.map { it.value }
            val kind = work.entries.firstOrNull { it.value.containsMatchIn(body) }?.key
                ?: calledHelpers.firstOrNull { it != "propertyWork" }
                ?: "network".takeIf { reachesNetwork(name, ownerOf(code, region.start), body, code, networkIndex) }
                ?: "disk".takeIf { reachesNetwork(name, ownerOf(code, region.start), body, code, diskIndex, diskSeed) }
                ?: "passedWork".takeIf { passed.any { p -> Regex("""(?<![\w.])$p\s*\(""").containsMatchIn(body) } }
                ?: "propertyWork".takeIf { invokesAny(body, properties) || "propertyWork" in calledHelpers }
                ?: return@mapNotNull null
            "$name:$owner:$kind"
        }.distinct()
    }

    /**
     * Network reached through other calls, in any file and any number of steps: a call on a value of a type that goes to
     * the network ([networkTypes]), or of a type with a function that reaches it, or of a function of the same class or
     * file that does. The types of values are read from their declarations in the file (`name: Type`, `val name =
     * Type(`). The one-step, same-file helpers above did not see a sign-in's requests behind its API class.
     */
    private val networkTypes = setOf("FutachaHttp", "HttpClient", "OkHttpClient")

    private class Fn(
        val file: String, val owner: String?, val name: String, val body: String, val types: Map<String, String>,
        /** A top-level extension (`fun Type.name(`): called on a receiver. */
        val extension: Boolean = false,
        val scope: TopScope = TopScope("", emptyMap()),
    )

    /**
     * Which top-level function a bare name means in a file, as Kotlin decides it: one imported by that name, else one of
     * the file's own package. Matching top-level names across all files linked every `read` or `transaction` with some
     * other file's function of that name.
     */
    private class TopScope(val pkg: String, val imports: Map<String, String>) {
        fun resolve(name: String): String = imports[name] ?: "$pkg.$name"
    }

    private fun scopeOf(code: String): TopScope = TopScope(
        Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE).find(code)?.groupValues?.get(1).orEmpty(),
        Regex("""^\s*import\s+([\w.]+?)(?:\s+as\s+(\w+))?\s*$""", RegexOption.MULTILINE).findAll(code)
            .associate { m -> (m.groupValues[2].ifEmpty { m.groupValues[1].substringAfterLast('.') }) to m.groupValues[1] },
    )

    /**
     * "Type.function" and "file#function" of every function that reaches the network, worked out to a fixed point; a
     * top-level function is also "top#package.function", and a top-level extension "ext#package.function", reached
     * from the files that import it or share its package ([TopScope]).
     * 2026-12-21: the board api reached the network only through top-level helpers of another file
     * (`withHttpBoardApiRetry`, `executeHttpBoardApiTextGet`), so `fetchCatalog` never entered the index and a catalog
     * load held a board's lock over its requests unseen.
     */
    private val networkIndex: Set<String> by lazy { networkIndexOf(files.map { it.nameWithExtension to it.text }) }

    /**
     * The same for the disk, 2026-12-18: the AI settings and usage were written to the disk under a Mutex through an
     * interface (`storage.write`, whose Android implementation writes the file) and through another class's function
     * (`usage.responses`), which the one-step, same-file rule did not see. A function of a class reaches what its
     * implementation in another class does: "Impl.write" reaching the disk makes "Interface.write" reach it.
     */
    private val diskSeed = Regex(work.getValue("disk").pattern + "|" + work.getValue("commit").pattern)
    private val diskIndex: Set<String> by lazy { networkIndexOf(files.map { it.nameWithExtension to it.text }, diskSeed) }

    private fun networkIndexOf(sources: List<Pair<String, String>>, seed: Regex = work.getValue("network")): Set<String> {
        val all = sources.flatMap { (name, text) -> functionsOf(name, blankCommentsAndStrings(text)) }
        val supertypes = sources.flatMap { (_, text) -> supertypesOf(blankCommentsAndStrings(text)).entries }.groupBy({ it.key }, { it.value })
            .mapValues { (_, lists) -> lists.flatten().toSet() }
        val reached = HashSet<String>()
        do {
            val before = reached.size
            all.forEach { fn ->
                if (calls(fn.file, fn.owner, fn.body, fn.types, reached, seed, fn.scope)) {
                    reached += "${fn.file}#${fn.name}"
                    if (fn.owner == null) reached += (if (fn.extension) "ext#" else "top#") + fn.scope.resolve(fn.name)
                    fn.owner?.let { owner -> reached += "$owner.${fn.name}"; supertypes[owner].orEmpty().forEach { reached += "$it.${fn.name}" } }
                }
            }
        } while (reached.size != before)
        return reached
    }

    /**
     * Where a class header goes on after its name, type parameters and primary constructor (`class A<T> internal
     * constructor(...)`). Until 2026-12-21 the modifiers and `constructor` were not skipped: such a class (the board api)
     * had no supertypes and no body, so its functions had no owner and a call through its interface was not followed.
     * Shared by [supertypesOf] and [classesOf], so the two never read a header differently.
     */
    private fun afterPrimaryConstructor(code: String, afterName: Int): Int {
        var at = afterName
        while (at < code.length && code[at].isWhitespace()) at++
        if (at < code.length && code[at] == '<') at = close(code, at, '<', '>') + 1
        while (at < code.length && code[at].isWhitespace()) at++
        Regex("""(?:(?:@\w+(?:\([^()]*\))?|private|internal|protected|public)\s+)*constructor\s*""").matchAt(code, at)
            ?.let { at = it.range.last + 1 }
        if (at < code.length && code[at] == '(') at = close(code, at, '(', ')') + 1
        return at
    }

    /** The supertypes each class or object of [code] names in its header (`class A(...) : B, C(...) {`). */
    private fun supertypesOf(code: String): Map<String, List<String>> =
        Regex("""\b(?:class|object)\s+(\w+)""").findAll(code).mapNotNull { m ->
            val at = afterPrimaryConstructor(code, m.range.last + 1)
            val header = code.substring(at, code.indexOf('{', at).takeIf { it >= 0 } ?: return@mapNotNull null)
            if (!header.trimStart().startsWith(":")) return@mapNotNull null
            m.groupValues[1] to Regex("""(?:^|,)\s*([A-Z]\w*)""").findAll(header.trimStart().removePrefix(":")).map { it.groupValues[1] }.toList()
        }.toMap()

    private fun calls(file: String, owner: String?, body: String, types: Map<String, String>, reached: Set<String>,
        seed: Regex = work.getValue("network"), scope: TopScope = TopScope("", emptyMap())): Boolean {
        val body = withoutLaunched(body)
        if (seed.containsMatchIn(body)) return true
        val typed = Regex("""(?<![\w.])(\w+)\??\.(\w+)\s*[({]""").findAll(body).any { m ->
            val type = types[m.groupValues[1]] ?: return@any false
            (seed === work.getValue("network") && type in networkTypes) || "$type.${m.groupValues[2]}" in reached
        }
        if (typed) return true
        // A top-level extension called on a receiver (`client.executeText(`).
        if (Regex("""\.\s*(\w+)\s*[({]""").findAll(body).any { "ext#${scope.resolve(it.groupValues[1])}" in reached }) return true
        return Regex("""(?<![\w.])(\w+)\s*[({]""").findAll(body).any { m ->
            val called = m.groupValues[1]
            "$file#$called" in reached || (owner != null && "$owner.$called" in reached) || "top#${scope.resolve(called)}" in reached
        }
    }

    /**
     * [body] without the blocks it launches (`launch { … }`): a launched block runs on its own, not in the caller's
     * steps, so a function that only launches network work does not wait on it (found when the rule began to follow
     * top-level functions: the network services' start, which launches their build under its monitor). An `async`
     * stays: its `await` waits.
     */
    private fun withoutLaunched(body: String): String {
        val out = StringBuilder(body)
        Regex("""(?<![\w])launch\s*(?:\([^()]*\))?\s*\{""").findAll(body).forEach { m ->
            val open = m.range.last
            for (k in open + 1 until close(body, open)) if (out[k] != '\n') out.setCharAt(k, ' ')
        }
        return out.toString()
    }

    private fun reachesNetwork(file: String, owner: String?, body: String, code: String, index: Set<String>,
        seed: Regex = work.getValue("network")): Boolean = calls(file, owner, body, typesOf(code), index, seed, scopeOf(code))

    /** The declared types of the names in a file: `name: Type` (properties, parameters) and `val name = Type(`. */
    private fun typesOf(code: String): Map<String, String> {
        val types = HashMap<String, String>()
        // Not an annotation's use-site target (`@file:OptIn`): it named `file` OptIn in a file whose `val file = CopiedFile(`
        // wrote the cookies, and the rule did not follow the write (2026-12-21).
        Regex("""(?<![@\w])(\w+)\s*:\s*([A-Z]\w*)""").findAll(code).forEach { types.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        Regex("""\b(?:val|var)\s+(\w+)\s*=\s*([A-Z]\w*)\s*\(""").findAll(code).forEach { types.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        // A lambda's named parameter takes its receiver's type (`repository?.let { it2 -> it2.read() }`): 2026-12-21, a
        // cookie read from the disk under the boards' lock went through one, and the rule did not see whose call it was.
        Regex("""\b(\w+)\??\.(?:let|also|takeIf|takeUnless)\s*\{\s*(\w+)\s*->""").findAll(code).forEach { m ->
            types[m.groupValues[1]]?.let { type -> types.putIfAbsent(m.groupValues[2], type) }
        }
        return types
    }

    /** The class, object or interface whose body holds [at], innermost first; null at the top level. */
    private fun ownerOf(code: String, at: Int): String? = classesOf(code).filter { at in it.second }.minByOrNull { it.second.last - it.second.first }?.first

    private fun classesOf(code: String): List<Pair<String, IntRange>> =
        Regex("""\b(?:class|object|interface)\s+(\w+)""").findAll(code).mapNotNull { m ->
            val at = afterPrimaryConstructor(code, m.range.last + 1)
            val open = code.indexOf('{', at).takeIf { it >= 0 } ?: return@mapNotNull null
            // Only supertypes between the header and its body; otherwise the class has no body.
            if (!Regex("""^[\s\w:<>,.()?*@]*$""").matches(code.substring(at, open))) return@mapNotNull null
            m.groupValues[1] to (open..close(code, open))
        }.toList()

    /**
     * Where an expression body ends: the line where its brackets close (`= runCatching {` over several lines). Taking only
     * its first line left the work inside unseen (2026-12-21: the cookie file's write, read under the boards' lock).
     */
    private fun expressionEnd(code: String, start: Int): Int {
        var depth = 0
        for (i in start until code.length) {
            when (code[i]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> if (--depth < 0) return i
                '\n' -> if (depth == 0) return i
            }
        }
        return code.length
    }

    private fun functionsOf(file: String, code: String): List<Fn> {
        val types = typesOf(code)
        val scope = scopeOf(code)
        return Regex("""\bfun\s+(?:<[^>]*>\s*)?([\w.]+\.)?(\w+)\s*\(""").findAll(code).mapNotNull { m ->
            val bodyStart = code.indexOfAny(charArrayOf('{', '='), close(code, code.indexOf('(', m.range.last), '(', ')')).takeIf { it >= 0 }
                ?: return@mapNotNull null
            val end = if (code[bodyStart] == '{') close(code, bodyStart) else expressionEnd(code, bodyStart)
            Fn(file, ownerOf(code, m.range.first), m.groupValues[2], code.substring(bodyStart, end), types,
                extension = m.groupValues[1].isNotEmpty(), scope = scope)
        }.toList()
    }

    /**
     * 2026-12-21: the boards' first-use lock read the cookies (whose storage reads and writes its file) through a lambda's
     * named parameter, and the rule did not follow it. Each step of that chain is reached.
     */
    @Test fun theDiskRuleFollowsTheCookiesUnderTheBoardsLock() {
        listOf(
            "PersistentCookieStorage.persistSnapshot",
            "PersistentCookieStorage.hasValidCookieFor",
            "CookieRepository.hasValidCookieFor",
            "DefaultBoardRepositorySupport.kt#hasDefaultBoardRepositoryCookies",
        ).forEach { step -> assertTrue("the disk is reached through $step", step in diskIndex) }
    }

    @Test fun theDiskRuleFollowsAnInterfaceToItsImplementation() {
        val storage = """
            interface AiConnectionStorage { fun write(value: String) }
            class AndroidAiConnectionStorage(private val file: File) : AiConnectionStorage {
                override fun write(value: String) = file.writeText(value)
            }
            class OpenAiUsageTracker(private val storage: AiConnectionStorage) {
                suspend fun responses(id: String) = storage.write(id)
            }
        """.trimIndent()
        val store = """
            class AiConnectionStore(private val storage: AiConnectionStorage) {
                private val mutex = Mutex()
                internal val usage = OpenAiUsageTracker(storage)
                suspend fun save(next: String) = mutex.withLock { storage.write(next) }
                suspend fun record(id: String) = mutex.withLock { usage.responses(id) }
                suspend fun read() = mutex.withLock { 1 }
            }
        """.trimIndent()
        val index = networkIndexOf(listOf("Storage.kt" to storage, "Store.kt" to store), diskSeed)
        val code = blankCommentsAndStrings(store)
        val found = lockRegions(code).filter { region ->
            reachesNetwork("Store.kt", ownerOf(code, region.start), code.substring(region.start, region.end + 1), code, index, diskSeed)
        }.map { region -> Regex("""\bfun\s+(\w+)""").findAll(code.substring(0, region.start + 1)).last().groupValues[1] }
        assertEquals(listOf("save", "record"), found)
    }

/**
     * A class's function that reaches the network only through top-level functions of another file, called bare or on a
     * receiver, is seen (the board api's catalog load, 2026-12-21).
     */
    @Test fun theNetworkRuleFollowsTopLevelFunctionsOfOtherFiles() {
        val helpers = """
            suspend fun <T> withRetry(block: suspend () -> T): T = block()
            suspend fun executeTextGet(client: FutachaHttp, url: String) = client.execute(url) { it }
            suspend fun FutachaHttp.fetchPage(url: String) = execute(url) { it }
        """.trimIndent()
        val api = """
            class BoardApi(private val client: FutachaHttp) {
                suspend fun fetchCatalog(board: String) = withRetry { executeTextGet(client = client, url = board) }
                suspend fun fetchThread(url: String) = client.fetchPage(url)
                suspend fun local(board: String) = board.length
            }
            class Repository(private val api: BoardApi) {
                private val locks = Mutex()
                suspend fun catalog(board: String) = locks.withLock { api.fetchCatalog(board) }
                suspend fun thread(url: String) = locks.withLock { api.fetchThread(url) }
                suspend fun size(board: String) = locks.withLock { api.local(board) }
            }
        """.trimIndent()
        val index = networkIndexOf(listOf("Helpers.kt" to helpers, "Api.kt" to api))
        val code = blankCommentsAndStrings(api)
        val found = lockRegions(code).filter { region ->
            reachesNetwork("Api.kt", ownerOf(code, region.start), code.substring(region.start, region.end + 1), code, index)
        }.map { region -> Regex("""\bfun\s+(\w+)""").findAll(code.substring(0, region.start + 1)).last().groupValues[1] }
        assertEquals(listOf("catalog", "thread"), found)
        assertTrue("the real board api is followed", "BoardApi.fetchCatalog" in networkIndex)
    }

    @Test fun theNetworkRuleFollowsCallsIntoOtherFiles() {
        val api = """
            class SignInApi(private val http: FutachaHttp) {
                suspend fun start(slug: String) = send(slug)
                private suspend fun send(path: String) = http.execute(path) { it }
            }
        """.trimIndent()
        val auth = """
            class SignIn(private val api: SignInApi, private val store: Store) {
                private val mutex = Mutex()
                suspend fun begin() = mutex.withLock { load(); api.start("b") }
                suspend fun after() { val s = api.start("b"); mutex.withLock { store.save(s) } }
                private fun load() = 1
            }
        """.trimIndent()
        val index = networkIndexOf(listOf("Api.kt" to api, "Auth.kt" to auth))
        assertTrue(index.toString(), "SignInApi.start" in index && "SignInApi.send" in index)
        val code = blankCommentsAndStrings(auth)
        val found = lockRegions(code).filter { region ->
            reachesNetwork("Auth.kt", ownerOf(code, region.start), code.substring(region.start, region.end + 1), code, index)
        }.map { region -> Regex("""\bfun\s+(\w+)""").findAll(code.substring(0, region.start)).last().groupValues[1] }
        assertEquals(listOf("begin"), found)
    }

    /**
     * The places today (2026-12-14), to be moved as scheduled. OpenAiService's analyses, seen first by the network
     * rule that follows calls (2026-12-15), held the analysis lock over their requests; they run on the analysis queue
     * now and are off this table. The store choices' imports run under DatabaseDecisions' lock (passed work), as they
     * ran under each choice's own lock before.
     */
    private val known: Set<String> = sortedSetOf(
        // 2026-12-21: found when the rule began to read a lambda's named parameter as its receiver's type, to skip an
        // annotation's use-site target (`@file:`) when it reads the types of names, and to read an expression body to the
        // line its brackets close (each had hidden a disk or network call). Six of them were here as passed work; the
        // boards' first-use lock (the audit's) was moved off the disk. These are the next places to move
        // (docs/audit-evaluation-and-plan-2026-12-15.md, stage 17).
        // 2026-12-21 (later): found when the rule began to read Coil's disk cache and the handles it opens. The original-media
        // store clears and closes them under its lock, with its join, load and write below: the class moves as a whole.
        "OriginalMediaStore.kt:clear:disk",
        "OriginalMediaStore.kt:lingerLocked:disk",
        "OriginalMediaStore.kt:release:disk",
        "AndroidCompatibilityStore.kt:backUpUserDataIfDue:disk",
        "AndroidCompatibilityStore.kt:ensureInitialized:disk",
        "AndroidCompatibilityStore.kt:locked:disk",
        "AndroidCompatibilityStore.kt:read:disk",
        "AndroidCompatibilityStore.kt:resetWatchResultFailures:disk",
        "AndroidCompatibilityStore.kt:transaction:disk",
        "AndroidExperienceProfileStore.kt:beginSwitchWithCommitBarrier:disk",
        "AndroidExperienceProfileStore.kt:persistRequestedProfileWithCommitBarrier:commit",
        "AndroidModeSwitchCoordinator.kt:recoverIfNeeded:disk",
        "AndroidModeSwitchCoordinator.kt:switchTo:disk",
        "CompatDatabases.kt:acquire:disk",
        "CompatDatabases.kt:startNow:disk",
        "FutachaSharedFeatures.kt:restore:disk",
        "HybridModerationService.kt:isUndecided:network",
        "OpenAiHttpClient.kt:sharedOpenAiHttp:network",
        "PersistentCookieStorage.kt:persistSnapshot:disk",
        "SharedDataMigrations.kt:run:disk",
        // 2026-12-18: found when the rule began to follow the disk into other classes and through an interface to its
        // implementation (the AI settings' and usage's places, the first it found, were moved onto WorkQueues). These
        // write or read the disk through a class of their own under a lock; they are the next places to move
        // (docs/android-fix-progress-inventory-2026-12-15.md).
        "CompatDatabaseOpener.kt:refusingAfterSetAside:disk",
        "SavedThreadRepository.kt:recoverUnindexedThreadsOnce:disk",
        "SavedThreadRepositoryDeletionSupport.kt:executeSavedThreadDeleteOperation:disk",
        "AbandonedSessions.kt:beforeFirstSession:disk",
        "AndroidExperienceProfileStore.kt:runIfGenerationCurrent:passedWork",
        "AndroidVideoPlaybackCache.kt:getOrCreate:disk",
        "AppStateCachedSnapshotSupport.kt:mutateAppStateCachedSnapshot:passedWork",
        "AppStateLockSupport.kt:withLockOnIo:passedWork",
        "AppStateScrollPersistenceSupport.kt:scheduleAppStateHistoryScrollPersistence:passedWork",
        "AppStateStorageMutationSupport.kt:updateBoards:passedWork",
        "AppStateStore.kt:updateMediaFeatureSettings:passedWork",
        "CatalogWatchAlertRefresher.kt:fetchWatchSourceCatalogs:passedWork",
        "CpuInferenceOrt.kt:run:passedWork",
        "DatabaseDecisions.kt:choose:passedWork",
        // Passed work before 2026-12-21; with top-level functions followed, the cookie setup it is given is seen to write
        // the cookie file.
        "DefaultBoardRepositoryExecutionSupport.kt:initializeDefaultBoardRepositoryCookies:disk",
        "HistoryRefreshRunGate.kt:runExclusive:passedWork",
        "HttpBoardApiExecutionSupport.kt:getOrLoadHttpBoardApiPostingConfig:passedWork",
        "ImageZipSaveService.kt:save:disk",
        "KeyedMutex.kt:withLock:passedWork",
        "KeyedMutex.kt:withLockOrNull:passedWork",
        "LatestChanges.kt:ifLatest:passedWork",
        "MobileSamSegmenter.kt:segment:passedWork",
        "ModelStore.kt:download:disk",
        "OriginalMediaStore.kt:join:disk",
        "OriginalMediaStore.kt:load:disk",
        "OriginalMediaStore.kt:write:disk",
        "PersistentCookieStorage.kt:locked:passedWork",
        "PromptMediaSource.kt:parseIdentity:passedWork",
        "RoutedHistoryStore.kt:importing:passedWork",
        "SavedThreadRepository.kt:clearIndex:disk",
        "SavedThreadRepository.kt:findOrphanStorageIdsForHistoryIdentity:disk",
        "SavedThreadRepository.kt:publishSettled:disk",
        "SavedThreadRepository.kt:purgeAllStorage:disk",
        "SavedThreadRepository.kt:readPersistedPurgeCutoffMillis:disk",
        "SavedThreadRepository.kt:resumeInterruptedPurgeIfNeeded:disk",
        // The lock is one saved folder's: a save into it holds it for all its writes, so that a delete never comes between.
        "SaveDirectories.kt:withFolderOfAnAutoSave:passedWork",
        "SavedThreadRepository.kt:withIndexLockUnrouted:passedWork",
        "SavedThreadRepository.kt:withPurgeCheckInIndexTransaction:passedWork",
        "SetAsideOnCorruptionOpenHelperFactory.kt:onCorruption:disk",
        "ThreadSaveExecutionSupport.kt:withThreadSaveMediaWriteLock:passedWork",
        "ThreadScreenContentHost.kt:runThreadAiInferenceWithTimeout:passedWork",
        "ToshiakiCustomFont.kt:changeCompatCustomFont:passedWork",
        "ToshiakiMediaSupport.kt:getOrLoad:passedWork",
        "ToshiakiThreadLoading.kt:loadToshiakiThreadLocked:network",
        "TreeChildIndex.kt:child:passedWork",
        "VideoEditSource.kt:close:disk",
        "VideoEditSource.kt:useFile:passedWork",
        "VoicePcmPlayer.kt:prepare:passedWork",
        "WatchSyncStartGate.kt:startIfAsked:passedWork",
        "WatchSyncStartGate.kt:stop:passedWork",
        // Seen since 2026-12-15, when the rule learned to follow a property of a function type (its work is set elsewhere),
        // each read on 2026-12-16. Moved out: the あいもげ clients' make (made outside any lock, the first kept) and the AI
        // installer's look for the runtime (before its lock). Kept, each for the reason beside it:
        // - a coroutine Mutex that keeps a read, a comparison and a write of the app lock's failed attempts one step
        //   (a waiter holds no thread; two at once would each count from the same stored value):
        "FutachaAppLockAttemptsPersistence.kt:load:propertyWork",
        "FutachaAppLockAttemptsPersistence.kt:save:propertyWork",
        // - the original-media worker's Mutex (the function named is the last one above it): one change of the cache at a
        //   time, the old one cleared and closed before the new one opens on the same files; taken by that one worker and
        //   the session's close, never by a reader, and a waiter holds no thread:
        "OriginalMediaSession.kt:mayHaveCached:propertyWork",
        // - a Mutex around the one-time choice of where the data lives (Room or the files): every caller needs the choice
        //   before it can read, so it waits for it either way; the choice is made once and kept:
        "RoutedHistoryStore.kt:store:propertyWork",
        "RoutedOwnPostStorage.kt:decide:propertyWork",
        // - a Mutex that keeps one disk cache per folder: making a cache opens nothing (Coil reads its journal on first use):
        "SharedImageDiskCache.kt:acquire:propertyWork",
        // - the speech engine's Mutex: the native engine speaks one text at a time, on its own thread:
        "VoicevoxSpeechEngine.kt:speakIn:propertyWork",
        // - a monitor around memory only: the handover is a channel's trySend and the log writes on its own executor; the
        //   lock keeps waiting watch commands in their order:
        "WatchUiCommandQueue.kt:flushWhenStarted:propertyWork",
        "WatchUiCommandQueue.kt:submit:propertyWork",
        // - a monitor around memory only (checked 2026-12-21): the kept-drawing keeper hands the write or the delete to the
        //   kept-drawing queue (a channel's trySend) and the queue touches the disk later, off the monitor:
        "ToshiakiDrawingRecovery.kt:discard:disk",
        "ToshiakiDrawingRecovery.kt:keepIfChanged:disk",
        // - the persistent log's monitor (checked 2026-12-21): taken only by background writers (the log thread, the logcat
        //   capture thread, and the crash recorder on a thread that is ending, whose line must be written before the
        //   process goes); it keeps one append and its rotation whole, and no screen's thread ever waits on it:
        "Logger.kt:appendPersistentLogNow:disk",
        "Logger.kt:resolvePersistentLogFile:disk",
        // - the favourite pictures' per-folder order (checked 2026-12-21, found once the rule read an argument holding a
        //   call): one save or removal of a folder at a time, a coroutine Mutex (a waiter holds no thread); a removal first
        //   stops the save before it (KeyedGenerations.stopOlderWork), so it never waits out a download:
        "FutaberFavoriteImages.kt:futaberDeleteFavoriteImages:disk",
        "FutaberFavoriteImages.kt:futaberSaveFavoriteImages:disk",
        //   and the leftover sweep's removal of a folder no favourite names, in the same per-folder order:
        "FutaberLeftoverFiles.kt:futaberSweepFavoriteFolders:disk",
        // 2026-12-21, found when the rule began to follow top-level functions of other files (package and imports):
        // - the saved threads' index write under the index's own lock (as the other index steps above).
        "SavedThreadRepository.kt:saveIndex:disk",
        // - a test's reset of the あいもげ clients: it stores the factories (lambdas), and makes no client under the monitor.
        "AimogeClients.kt:resetForTest:network",
        // Seen since 2026-12-15, when the rule learned WaitedLocks' forms: before, a hand-written `lock()` counted only up
        // seen. Each is a coroutine Mutex that keeps that work one at a time (a waiter holds no thread).
        // to the next `.unlock()`, which in these was the one on the timeout's way out, so the work under them was not
    )
}
