package com.valoser.futacha.shared.classic

import android.content.Context
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.ClassicSql
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql
import com.valoser.futacha.shared.state.classicstore.SupportCompatSql
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job

/**
 * 12-S1 (design part 2, 2-3): the statement log of the compatibility store's unit tests.
 *
 * Off unless the test JVM has the system property `futacha.compatSqlLog` (the Gradle tasks `compatSqlLogFramework`
 * and `compatSqlLogRoom` set it). Then every store made by [androidCompatibilityStore] records each [ClassicSql] call:
 *  - `a`: on today's helper ([com.valoser.futacha.shared.state.classicstore.FrameworkCompatSql]; the store's openWithHelperForTest);
 *  - `b`: on Room ([SupportCompatSql] over `FutachaDatabase.openHelper.writableDatabase`), the file opened by the
 *    app's own opening sequence (CompatDatabaseOpener; since 12-S1 the product path, so nothing is set for it).
 * Each store's log goes to `<futacha.compatSqlLogDir>/<test class>#<test method>#<n>.log` when the JVM exits (n counts
 * the stores one test made, in order). One line per call, normalized ([normalize]) and put in order
 * ([StatementLog]) so that two runs of the same code write the same files.
 */
internal object CompatSqlLogForTest {
    private val mode: String? = System.getProperty("futacha.compatSqlLog")
    private val directory: File? = System.getProperty("futacha.compatSqlLogDir")?.let(::File)

    /** Store logs by file name; written once, when the JVM exits. */
    private val logs = ConcurrentHashMap<String, StatementLog>()
    private val storesPerTest = ConcurrentHashMap<String, Int>()

    /** Epoch milliseconds read from the clock during the run fall in this window (see [normalize]). */
    private val nowWindow = System.currentTimeMillis().let { now -> (now - WINDOW_MILLIS)..(now + WINDOW_MILLIS) }

    init {
        if (mode != null) {
            require(mode == "a" || mode == "b") { "futacha.compatSqlLog must be a or b, not $mode" }
            requireNotNull(directory) { "futacha.compatSqlLogDir is not set" }
            Runtime.getRuntime().addShutdownHook(Thread { writeLogs() })
        }
    }

    fun attach(store: AndroidCompatibilityStore, context: Context, databaseName: String) {
        // Every run names the test, not only the record runs: a store made outside a test method (in a @Before, or a
        // helper it calls) cannot be named, and failed only in the gate's record runs, never in the everyday ones.
        // A test the record runs leave out (the build's list) needs no name.
        val test = currentTest() ?: return
        if (mode == null) return
        val ordinal = storesPerTest.merge(test, 1, Int::plus)!!
        val fileName = "$test#$ordinal.log"
        val log = StatementLog()
        check(logs.putIfAbsent(fileName, log) == null) { "Two logs named $fileName" }
        withoutTheExpiryJob(store)
        store.compatSqlWrapperForTest = { sql -> RecordingCompatSql(sql, log::add) }
        if (mode == "a") store.openWithHelperForTest = true
        // 12-S7 (design 6-1): the log keeps today's history route in both modes.
        store.historyImportOffForTest = true
    }

    /**
     * The job that expires closed tabs starts by itself after a close, and never runs in a recorded store. Most tests close
     * at a small fixed time while the store's clock is the real one, so the job ran at once: whether it had taken the
     * record away before the test's next read, and where its own statements stood, changed from run to run. The same reads
     * and deletes are recorded where a test asks for them (the load of the closed tabs).
     */
    fun withoutTheExpiryJob(store: AndroidCompatibilityStore) {
        store.closedBatchExpiryContextForTest = Job().apply { cancel() }
    }

    /**
     * One store's log. A read outside any transaction has no place in the order: a screen makes it at a moment of its own,
     * and a test that waits for an answer repeats it until the answer comes. Those reads are kept once each, sorted, after
     * the rest, so a read added, lost or made for each row (its arguments differ) still changes the log. Transactions, and
     * writes anywhere, keep their order and their number.
     */
    internal class StatementLog {
        private val uuids = mutableMapOf<String, String>()
        private val ordered = mutableListOf<String>()
        private val looseReads = sortedSetOf<String>()
        /** Threads inside a transaction, with its depth: a transaction belongs to its thread. */
        private val transactions = mutableMapOf<Thread, Int>()

        @Synchronized fun add(statement: RecordingCompatSql.Statement) {
            val thread = Thread.currentThread()
            val line = normalize(statement.toString(), uuids)
            if (statement.method in READS && thread !in transactions) looseReads += line else ordered += line
            when (statement.method) {
                "beginTransaction" -> transactions.merge(thread, 1, Int::plus)
                "endTransaction" -> transactions.computeIfPresent(thread) { _, depth -> (depth - 1).takeIf { it > 0 } }
            }
        }

        @Synchronized fun lines(): List<String> =
            if (looseReads.isEmpty()) ordered.toList() else ordered + "Reads outside a transaction, each once:" + looseReads

        private companion object {
            val READS = setOf("query", "rawQuery", "longForQuery", "queryNumEntries", "simpleQueryForLong")
        }
    }

    /**
     * Makes a statement's text the same from run to run:
     *  - newlines and tabs are escaped, so one call is one line;
     *  - random UUIDs (closed-tab batches and the like) become `<uuid:k>`, and the random half of a post attachment's
     *    folder name (`compat_post_attachments/<hash>-<random>/`) `<random:k>`, k counting them in the order this
     *    store's log first shows them;
     *  - paths under the JVM's temporary directory (each test's `Files.createTempDirectory`, whose name ends in a random
     *    number) become `<tmp:prefix>`;
     *  - 13-digit numbers within [WINDOW_MILLIS] of the run's start, which can only come from `System.currentTimeMillis`
     *    (the tests' fixed clocks are years away), become `<now>`.
     */
    private fun normalize(text: String, uuids: MutableMap<String, String>): String {
        var line = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        line = UUID.replace(line) { match -> uuids.getOrPut(match.value.lowercase()) { "<uuid:${uuids.size + 1}>" } }
        line = ATTACHMENT_DIRECTORY.replace(line) { match ->
            match.groupValues[1] + uuids.getOrPut(match.groupValues[2]) { "<random:${uuids.size + 1}>" }
        }
        line = temporaryDirectories.fold(line) { current, pattern ->
            pattern.replace(current) { match -> "<tmp:${match.groupValues[1]}>" }
        }
        line = MILLIS.replace(line) { match ->
            if (match.value.toLong() in nowWindow) "<now>" else match.value
        }
        return line
    }

    private val temporaryDirectories: List<Regex> by lazy {
        val tmp = File(System.getProperty("java.io.tmpdir")).absoluteFile
        listOfNotNull(tmp.path, runCatching { tmp.canonicalPath }.getOrNull())
            .map { it.trimEnd('/') }.distinct().sortedByDescending { it.length }
            .map { Regex(Regex.escape(it) + "/([A-Za-z_.-]*?)-?\\d+") }
    }

    /** The class JUnit runs now, set by [testClassRule] (a base class's cases run under each subclass's name). */
    @Volatile private var runningTestClass: Class<*>? = null

    /**
     * 12-S3: for an abstract base class whose cases run under several subclasses (one per history store): the logs are
     * named after the subclass that runs the case, as they were before the cases moved into the base.
     */
    fun testClassRule(): org.junit.rules.TestRule = object : org.junit.rules.TestWatcher() {
        override fun starting(description: org.junit.runner.Description) { runningTestClass = description.testClass }
        override fun finished(description: org.junit.runner.Description) { runningTestClass = null }
    }

    /** The running test as `fully.qualified.Class#method`, from the frames of the thread that makes the store. */
    private fun currentTest(): String? {
        val frames = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk { it.toList() }
        var testClass: Class<*>? = null
        for (frame in frames) {
            val top = outermost(frame.declaringClass)
            val tests = testMethods(top)
            if (tests.isEmpty()) continue
            testMethodOf(frame, top, tests)?.let { return "${runningSubclassOf(top) ?: top.name}#$it" }
            testClass = testClass ?: top
        }
        if (testClass != null && isOutsideTheLog(testClass.name)) return null
        error("No test method in the stack that made the store: ${frames.joinToString { "${it.className}.${it.methodName}" }}")
    }

    /** The build's patterns (`futacha.compatSqlLogOutside`) of the tests the record runs leave out: `pkg.*` or a class. */
    private val outside: List<String> =
        System.getProperty("futacha.compatSqlLogOutside").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    internal fun isOutsideTheLog(className: String, patterns: List<String> = outside): Boolean = patterns.any { pattern ->
        if (pattern.endsWith(".*")) className.startsWith(pattern.removeSuffix("*")) else className == pattern
    }

    /** The running class's name when it extends [declaring] (compared by name: Robolectric loads its own copies). */
    private fun runningSubclassOf(declaring: Class<*>): String? {
        val running = runningTestClass ?: return null
        val ancestors = generateSequence(running.superclass) { it.superclass }.map { it.name }
        return running.name.takeIf { declaring.name in ancestors }
    }

    private fun outermost(type: Class<*>): Class<*> {
        var current = type
        while (true) current = current.enclosingClass ?: return current
    }

    private val testMethodsByClass = ConcurrentHashMap<Class<*>, Set<String>>()

    private fun testMethods(type: Class<*>): Set<String> = testMethodsByClass.getOrPut(type) {
        runCatching {
            type.declaredMethods.filter { it.isAnnotationPresent(org.junit.Test::class.java) }.mapTo(mutableSetOf()) { it.name }
        }.getOrDefault(emptySet())
    }

    private fun testMethodOf(frame: StackWalker.StackFrame, top: Class<*>, tests: Set<String>): String? {
        if (frame.methodName in tests) return frame.methodName
        // An indy lambda in the test class: `method$lambda$0`.
        frame.methodName.substringBefore('$').takeIf { it in tests }?.let { return it }
        // A lambda or local class (a suspend lambda, runBlocking's block): the method it was written in.
        var type: Class<*>? = frame.declaringClass
        while (type != null && type != top) {
            runCatching { type.enclosingMethod?.name }.getOrNull()?.takeIf { it in tests }?.let { return it }
            type.name.removePrefix(top.name + "$").substringBefore('$').takeIf { it in tests }?.let { return it }
            type = type.enclosingClass
        }
        return null
    }

    private fun writeLogs() {
        val target = directory ?: return
        target.mkdirs()
        logs.forEach { (fileName, log) ->
            val lines = log.lines()
            File(target, fileName.replace(Regex("[^A-Za-z0-9._#$-]"), "_"))
                .writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"))
        }
    }

    private const val WINDOW_MILLIS = 30L * 24 * 60 * 60 * 1000
    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    /** A saved post attachment's folder: `<the draft's key hash>-<a random 64-bit number>`. */
    private val ATTACHMENT_DIRECTORY = Regex("(compat_post_attachments/[0-9a-f]{16}-)([0-9a-f]{16})(?=/)")
    private val MILLIS = Regex("(?<![0-9])1[0-9]{12}(?![0-9])")
}
