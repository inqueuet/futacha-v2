package com.valoser.futacha.shared.ui.recomposition

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Phase 14 stage 1 (design 3-2): counts how often each of the app's composable functions runs, step by step, through
 * Compose's tracer hook (the compiler's trace markers; nothing in the app changes). [finish] writes the counts to
 * `src/test/recompositions/<name>.txt` (`-Pfutacha.recompositions=record`, then `record-max` a few times to keep the
 * highest of the runs: [higherSteps]) or compares with that file: a step may not
 * run more composable calls in all than its baseline (plus a small margin, see [finish]); fewer passes and is printed, so
 * stage 5 can show what it saved.
 * The per-function lines are there to read a difference, not compared one by one (a split renames functions).
 */
@OptIn(InternalComposeTracingApi::class)
internal class RecompositionRecorder {
    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val steps = mutableListOf<Pair<String, Map<String, Int>>>()

    fun start() {
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = true
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                val name = info.substringBefore(" (")
                if (name.startsWith("com.valoser.")) counts.computeIfAbsent(name) { AtomicInteger() }.incrementAndGet()
            }
            override fun traceEventEnd() {}
        })
    }

    fun stop() = Composer.setTracer(null)

    /** Composable calls counted since the last step (to wait until a step has stopped recomposing). */
    fun pending(): Int = counts.values.sumOf { it.get() }

    /** Ends a step: what ran since the previous one (or since [start]). */
    fun step(name: String) {
        steps += name to counts.mapValues { it.value.get() }.toSortedMap()
        counts.clear()
    }

    fun finish(name: String) {
        val text = buildString {
            for ((step, calls) in steps) {
                append("== ").append(step).append(" total=").append(calls.values.sum()).append('\n')
                for ((function, count) in calls) append(count).append(' ').append(function).append('\n')
            }
        }
        val file = File("src/test/recompositions/$name.txt")
        when (System.getProperty("futacha.recompositions")) {
            "record" -> {
                file.parentFile.mkdirs()
                file.writeText(text)
                return
            }
            "record-max" -> {
                file.parentFile.mkdirs()
                file.writeText(if (file.isFile) higherSteps(file.readText(), text) else text)
                return
            }
        }
        if (!file.isFile) fail("no baseline ${file.path}: run with -Pfutacha.recompositions=record")
        val baseline = totals(file.readText())
        val now = totals(text)
        assertTrue(baseline.keys == now.keys, "the steps changed: ${baseline.keys} → ${now.keys}")
        // Loads that finish a frame earlier or later move a step by a few calls between runs (seen: 243/244, 254/259, 398/416), so
        // a step fails only above its baseline plus 5 calls or 5 %, whichever is larger.
        val over = now.filter { (step, total) -> total > allowed(baseline.getValue(step)) }
        for ((step, total) in now) {
            val before = baseline.getValue(step)
            if (total != before) println("RECOMPOSITIONS|$name|$step|$before → $total")
        }
        if (over.isNotEmpty()) {
            fail("more recompositions than the baseline in $name: " + over.entries.joinToString { "${it.key} ${baseline[it.key]} → ${it.value}" } +
                "\n$text")
        }
    }

    internal companion object {
        /**
         * For each step, the section of [recorded] or [run] with the higher total. Background results (a board's tabs,
         * its items, their full titles) land in more or fewer frames from run to run: toshiaki's catalog step took 237 to
         * 284 calls with the same code (2026-12-16). One recorded run may be a low one, and then the check fails on an
         * ordinary run; recording with `record` once and `record-max` a few more times keeps the highest seen.
         */
        fun higherSteps(recorded: String, run: String): String {
            val before = sections(recorded)
            return sections(run).entries.joinToString("") { (step, section) ->
                val old = before[step]
                if (old != null && total(old) > total(section)) old else section
            }
        }

        private fun sections(text: String): Map<String, String> {
            val out = LinkedHashMap<String, StringBuilder>()
            var current: StringBuilder? = null
            for (line in text.lineSequence()) {
                if (line.startsWith("== ")) {
                    current = StringBuilder().also { out[line.removePrefix("== ").substringBefore(" total=")] = it }
                }
                if (line.isNotEmpty()) current?.append(line)?.append('\n')
            }
            return out.mapValues { it.value.toString() }
        }

        private fun total(section: String): Int = section.substringAfter(" total=").substringBefore('\n').toInt()
    }

    private fun allowed(baseline: Int): Int = baseline + maxOf(5, baseline * 5 / 100)

    private fun totals(text: String): Map<String, Int> = text.lineSequence()
        .filter { it.startsWith("== ") }
        .associate { line -> line.removePrefix("== ").substringBefore(" total=") to line.substringAfter(" total=").toInt() }
}
