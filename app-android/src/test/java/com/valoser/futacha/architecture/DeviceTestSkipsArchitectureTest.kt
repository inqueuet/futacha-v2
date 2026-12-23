package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A device test that tried nothing does not pass. A test that ended early with a line in the log (no volume key, no voice,
 * no keyboard) counted as passed, and an assumption after a wait whose failure was swallowed was counted by the runner in
 * its "OK (n tests)". So no device test leaves early, and each test that can be skipped is in
 * quality/device-tests-skipped.tsv with its reason, which the sweep compares with what was really skipped.
 */
class DeviceTestSkipsArchitectureTest {
    private val assumption = Regex("""\bassume(?:True|False|That|NoException|NotNull)\s*\(|\bAssumptionViolatedException\s*\(""")
    private val earlyEnd = Regex("""\breturn(?:@\w+)?[ \t]*(?=\n|\}|;|$)""")

    /** The functions of [text] with the bodies of nested ones blanked out of the outer ones. */
    private fun ownBodies(text: String): List<TestFunction> {
        val all = TestCode.functions(text)
        return all.map { outer ->
            outer.copy(body = all.filter { it !== outer && it.body.length < outer.body.length }
                .fold(outer.body) { body, inner -> body.replace(inner.body, " ".repeat(inner.body.length)) })
        }
    }

    private fun endingEarly(files: Map<String, String>): List<String> = files.flatMap { (path, text) ->
        ownBodies(text).filter { it.isTest && earlyEnd.containsMatchIn(it.body) }.map { "${path.substringAfterLast('/')}#${it.name}" }
    }.sorted()

    /** The tests that may end in an assumption: through their own body, a helper of the file or a @Before; @Ignore too. */
    private fun skippable(files: Map<String, String>): Set<String> = files.flatMap { (path, text) ->
        val functions = TestCode.functions(text)
        val tests = functions.filter { it.isTest }
        val reaching = functions.filter { assumption.containsMatchIn(it.body) }.map { it.name }.toMutableSet()
        do {
            val more = functions.filter { function -> function.name !in reaching && reaching.any { Regex("""\b\Q$it\E\s*[({]""").containsMatchIn(function.body) } }
            reaching += more.map { it.name }
        } while (more.isNotEmpty())
        val before = functions.any { Regex("""@(?:org\.junit\.)?Before(?:Class)?\b""").containsMatchIn(it.annotations) && it.name in reaching }
        val classIgnored = Regex("""@(?:org\.junit\.)?Ignore\b(?:\([^)]*\))?\s*(?:\w+\s+)*class\b""").containsMatchIn(TestCode.code(text))
        tests.filter { before || classIgnored || it.name in reaching || Regex("""@(?:org\.junit\.)?Ignore\b""").containsMatchIn(it.annotations) }
            .map { "${path.substringAfterLast('/').removeSuffix(".kt")}#${it.name}" }
    }.toSet()

    /** An assumption about something a swallowed failure decided: the promise itself broken reads as "not possible here". */
    private fun assumingASwallowedFailure(files: Map<String, String>): List<String> = files.flatMap { (path, text) ->
        TestCode.functions(text).filter { function ->
            val first = assumption.find(function.body)?.range?.first ?: return@filter false
            Regex("""\brunCatching\b|\bcatch\s*\(""").containsMatchIn(function.body.substring(0, first)) ||
                Regex("""\brunCatching\b|\bgetOrNull\b""").containsMatchIn(function.body.substring(first).substringBefore('\n'))
        }.map { "${path.substringAfterLast('/')}#${it.name}" }
    }.sorted()

    private fun listed(): Map<String, String> = File(TestCode.root, "quality/device-tests-skipped.tsv").readLines().drop(1)
        .filter { it.isNotBlank() }.associate { line -> line.split('\t').let { it[0] to it[1] } }

    @Test fun noDeviceTestEndsEarlyAsPassed() {
        assertTrue("no device tests read", TestCode.onDevice.values.sumOf { text -> TestCode.functions(text).count { it.isTest } } > 1_000)
        assertEquals("tests that leave early and count as passed", emptyList<String>(), endingEarly(TestCode.onDevice))
    }

    @Test fun everyTestThatCanBeSkippedIsListedWithItsReason() {
        assertEquals("quality/device-tests-skipped.tsv and the tests that can be skipped", skippable(TestCode.onDevice).toSortedSet(), listed().keys.toSortedSet())
        assertEquals("assumptions on a swallowed failure", emptyList<String>(), assumingASwallowedFailure(TestCode.onDevice))
    }

    /** Tests that choose their checks by the way of navigation run in both ways (the sweep's nav0 and nav2). */
    @Test fun theSweepRunsTheTestsOfTheWayOfNavigationInBothWays() {
        val reading = TestCode.onDevice.filterValues { "\"navigation_mode\"" in it }.keys.map { it.substringAfterLast('/').removeSuffix(".kt") }.sorted()
        val swept = Regex("""(?m)^NAV_CLASSES="([^"]*)"""").find(File(TestCode.root, "tools/dev/sweep.sh").readText())!!.groupValues[1].split(' ')
        assertTrue(reading.isNotEmpty())
        assertEquals(reading, swept)
        assertTrue(listed().filterValues { it != "always" }.keys.all { it.substringBefore('#') in swept })
    }

    @Test fun theRulesFindTheEarlierTests() {
        val earlier = mapOf(
            "ATest.kt" to """
                class ATest {
                    @Test fun aLogLineAndAway() { if (!spoke) { Log.i("t", "no voice"); return }; check() }
                    @Test fun insideABlock() = runBlocking { if (gone) return@runBlocking
                        check() }
                    @Test fun aNestedFunctionMayReturn() { fun walk(n: Int) { if (n == 0) return; walk(n - 1) }; walk(3) }
                    @Test fun aValueIsNoEarlyEnd() { val x = list.map { if (it > 1) return@map 1; 2 } }
                }
            """.trimIndent(),
            "BTest.kt" to """
                class BTest {
                    @Test fun direct() { val ready = runCatching { rule.waitUntil(5_000) { played } }.isSuccess
                        assumeTrue(ready) }
                    @Test fun throughAHelper() { needsGestures(); check() }
                    private fun needsGestures() = Assume.assumeTrue("gestures", mode == 2)
                    @Ignore("slow") @Test fun ignored() { check() }
                    @Test fun runs() { check() }
                }
            """.trimIndent(),
            "CTest.kt" to "class CTest {\n    @Before fun prepare() { assumeFalse(live) }\n    @Test fun one() { check() }\n}",
        )
        assertEquals(listOf("ATest.kt#aLogLineAndAway", "ATest.kt#insideABlock"), endingEarly(earlier))
        assertEquals(setOf("BTest#direct", "BTest#throughAHelper", "BTest#ignored", "CTest#one"), skippable(earlier))
        assertEquals(listOf("BTest.kt#direct"), assumingASwallowedFailure(earlier))
    }
}
