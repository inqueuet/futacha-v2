package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A write an owner of data was asked for runs to its end, even when its caller is cancelled meanwhile. The owners (the
 * stores and repositories the screens change data through) keep the promise once, for every screen and dialog that asks:
 * four modes, some hundred places, many on a screen's own scope. Before, a screen left, a dialog closed or a mode changed
 * while a write waited for its turn or was under way, and the change was dropped or cut half way (a cookie gone from the
 * WebView but not from the jar, an edit of the patrol words read but never written).
 *
 * - Each owner in [OWNERS]: every public suspending function starts with one of its parts (`finishOnceAsked`, or a queue
 *   whose caller waits for its work: `WorkQueue.CallerCancel.WaitsForItsWork`), or is listed with the reason it may stop
 *   with its caller.
 * - Every class of the production code named a store or a repository is an owner here or is listed in [NOT_OWNERS] with
 *   the reason: a new one is decided, not left out.
 * - `AndroidCompatibilityStore` (the classic modes' store): every write runs on `onTheWriter`, and each place that takes
 *   the store's lock is listed in [LOCK_TAKERS] with how it ends.
 */
class OwnerWritesFinishArchitectureTest {
    @Test fun everyPublicFunctionOfAnOwnerFinishesOnceAskedOrSaysWhyNot() {
        OWNERS.forEach { owner ->
            val text = owner.text()
            val functions = publicSuspendFunctions(text)
            val unfinished = functions.filterNot { (_, start) -> owner.parts.any { part -> startsWith(start, part) } }.map { it.first }
            assertEquals("public suspending functions of ${owner.name} that stop with their caller", emptyList<String>(), unfinished - owner.notAWrite.keys)
            val names = functions.map { it.first }.toSet()
            assertEquals("${owner.name}: names listed that are no longer there", emptySet<String>(), owner.notAWrite.keys - names)
            assertEquals("${owner.name}: names listed that finish once asked after all", emptySet<String>(), owner.notAWrite.keys - unfinished.toSet())
            (owner.parts - SHARED_PART).forEach { part ->
                val body = functionBody(text, part)
                assertTrue("${owner.name}.$part makes its caller wait for its work",
                    "WaitsForItsWork" in body || (owner.parts - part).any { Regex("""\b$it\b""").containsMatchIn(body) })
            }
        }
    }

    @Test fun everyStoreAndRepositoryIsDecided() {
        val found = ProductionCode.files.flatMap { file ->
            STORE_CLASS.findAll(blankCommentsAndStrings(file.text)).map { it.groupValues[1] }.toList()
        }.toSet()
        val decided = OWNERS.map { it.name }.toSet() + NOT_OWNERS.keys
        assertEquals("stores and repositories that are neither owners here nor listed with a reason", emptySet<String>(), found - decided)
        assertEquals("names listed that are no longer there", emptySet<String>(), decided - found)
    }

    @Test fun theSharedPartDoesNotStopWithItsCaller() {
        val text = blankCommentsAndStrings(file("util/FinishOnceAsked.kt").text)
        assertTrue(Regex("""fun <T> finishOnceAsked\(.*?\)\s*:\s*T\s*=\s*withContext\(NonCancellable\)""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(text))
    }

    @Test fun everyWriteOfTheCompatibilityStoreRunsOnTheWriter() {
        val text = blankCommentsAndStrings(file("state/classicstore/AndroidCompatibilityStore.kt").text)
        assertEquals("writes that bypass onTheWriter", 0, Regex("""withContext\(\s*writes\b""").findAll(text).count())
        assertTrue("onTheWriter does not stop with its caller",
            Regex("""fun <T> onTheWriter\(.*?\)\s*:\s*T\s*=\s*withContext\(NonCancellable \+ writes""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(text))
        assertEquals("places that take the lock", LOCK_TAKERS.keys, lockTakers(text))
        LOCK_TAKERS.forEach { (name, how) ->
            val body = functionBody(text, name)
            if (how == Ends.FINISHES) assertTrue("$name finishes once asked", "onTheWriter" in body || "NonCancellable" in body)
        }
        assertEquals("transactions run only inside the writer's own functions", setOf("mutate", "mutateThenCleanup"), callers(text, "transaction("))
    }

    @Test fun theRulesFindTheEarlierCode() {
        val earlier = """
            class AppStateStore {
                suspend fun setThemeMode(mode: ThemeMode) = preferenceOperations.setThemeMode(mode)
                suspend fun readHistory(): List<Entry> = historyOperations.read()
                internal suspend fun clearHistoryIf(covered: (List<Entry>) -> Boolean): List<Entry>? {
                    return null
                }
            }
        """.trimIndent()
        val parts = setOf(SHARED_PART)
        fun unfinished(text: String) = publicSuspendFunctions(text).filterNot { (_, start) -> parts.any { startsWith(start, it) } }.map { it.first }
        assertEquals(listOf("setThemeMode", "readHistory", "clearHistoryIf"), unfinished(earlier))
        val now = earlier.replace("= preferenceOperations.setThemeMode(mode)", "= finishOnceAsked { preferenceOperations.setThemeMode(mode) }")
            .replace("List<Entry>? {\n        return null\n    }", "List<Entry>? = finishOnceAsked {\n        return@finishOnceAsked null\n    }")
        assertEquals(listOf("readHistory"), unfinished(now))
        assertEquals(setOf("CookieRepository", "MixStore"), STORE_CLASS.findAll("class CookieRepository(\ninternal class MixStore(").map { it.groupValues[1] }.toSet())
        val earlierWriter = "private suspend fun <T> mutate(block: (Sql) -> T): T = withContext(writes) { transaction(block) }"
        assertEquals(1, Regex("""withContext\(\s*writes\b""").findAll(earlierWriter).count())
        assertEquals(setOf("mutate"), callers(earlierWriter, "transaction("))
    }

    private enum class Ends { FINISHES, STOPS_WITH_ITS_CALLER }

    private class Owner(val name: String, val path: String, val parts: Set<String> = setOf(SHARED_PART), val notAWrite: Map<String, String> = emptyMap()) {
        fun text(): String {
            val whole = blankCommentsAndStrings(ProductionCode.files.first { it.path.endsWith(path) }.text)
            val start = Regex("""class $name\b""").find(whole)?.range?.first ?: error("$name is not in $path")
            val next = Regex("""(?m)^(?:internal |private |public |open |abstract )*(?:class|object|interface) """).findAll(whole)
                .map { it.range.first }.firstOrNull { it > start } ?: whole.length
            return whole.substring(start, next)
        }
    }

    private companion object {
        const val SHARED_PART = "finishOnceAsked"
        const val READ = "a read"
        const val SWITCH_BARRIER = "waits for the mode's turn, then writes through written; a mode switch runs under its journal, " +
            "and one cut short is finished or undone at the next start"

        val OWNERS = listOf(
            Owner("AppStateStore", "shared/src/main/kotlin/state/AppStateStore.kt", notAWrite = mapOf(
                "boardRoute" to READ,
                "historyRoute" to READ,
                "readHistory" to READ,
                "readBoards" to READ,
                "storedBoardsUnreadable" to READ,
                "otherModeOpens" to READ,
                "setScrollDebounceScope" to "hands over the scope the scroll writes are put off on; writes nothing",
                "cancelAllPendingHistoryScrollUpdates" to "stops put-off scroll writes; writes nothing",
                "updateHistoryScrollPosition" to "a scroll position put off while it keeps changing: a newer one replaces it, " +
                    "and leaving the screen writes the last one through updateHistoryScrollPositionImmediately, which finishes",
            )),
            Owner("CookieRepository", "shared/src/main/kotlin/repository/CookieRepository.kt", notAWrite = mapOf(
                "listCookies" to READ,
                "requestCookies" to READ,
                "getCookiesFor" to READ,
                "webViewCookiesFor" to READ,
                "webViewPairsFor" to READ,
                "hasValidCookieFor" to READ,
                "commitOnSuccess" to "around the caller's request to a board, which stops with its caller",
                "commitEvenOnFailure" to "around the caller's request to a board, which stops with its caller",
            )),
            Owner("MixStore", "shared/src/main/kotlin/mix/MixStore.kt", notAWrite = mapOf("load" to READ)),
            Owner("ClassicWatcherRepository", "shared/src/main/kotlin/classic/ClassicWatcherRepository.kt", notAWrite = mapOf(
                "load" to "a read that leaves out the results past their time: a later read leaves them out again",
                "owingNotice" to READ,
            )),
            Owner("AiConnectionStore", "shared/src/main/kotlin/ai/AiConnectionStore.kt", parts = setOf(SHARED_PART, "inSettingsTurn", "changeKeys"),
                notAWrite = mapOf(
                    "load" to READ,
                    "executeRequest" to "a request to the AI service, which stops with its caller; what it records goes through recordResponse",
                )),
            Owner("AndroidExperienceProfileStore", "app-android/src/main/java/com/valoser/futacha/compat/AndroidExperienceProfileStore.kt",
                parts = setOf(SHARED_PART, "written"), notAWrite = mapOf(
                    "beginSwitchWithCommitBarrier" to SWITCH_BARRIER,
                    "persistRequestedProfileWithCommitBarrier" to SWITCH_BARRIER,
                    "runIfGenerationCurrent" to "runs the caller's block in the mode's turn; the block's own writes decide how they end",
                )),
        )

        /** Stores and repositories that are not owners the screens change data through, and why. */
        val NOT_OWNERS = mapOf(
            "AndroidCompatibilityStore" to "its own rule below: every write on onTheWriter",
            "AimogeBoardRepository" to "reads あいもげ over the network",
            "FutaboardRepository" to "ふたボード over the network: its sends are marked to outlive the screen, as the other boards'",
            "AimogeWriteRepository" to "sends to あいもげ: a send that must outlive the screen is marked so (Lint's WorkOutlivingTheScreen)",
            "DefaultBoardRepository" to "the boards over the network: its sends are marked to outlive the screen (Lint's WorkOutlivingTheScreen)",
            "FakeBoardRepository" to "the boards over the network, for previews and tests",
            "RoutingBoardRepository" to "the boards over the network: its sends are marked to outlive the screen",
            "FutachaSharedBoardRepository" to "the boards over the network: its sends are marked to outlive the screen",
            "FutachaStaticThreadRepository" to "a thread already read, shown again: reads only",
            "FutaberOfflineRepository" to "saved threads shown as a board: reads only",
            "SavedThreadRepository" to "its saves and deletes are marked to outlive the screen and run on lasting work",
            "AppStateHistoryFileStore" to "the history file of AppStateStore, reached only through it",
            "ProvisionalHistoryStore" to "inside AppStateStore, reached only through it",
            "RoomBoardStore" to "inside AppStateStore, reached only through it",
            "RoomHistoryStore" to "inside AppStateStore, reached only through it",
            "RoomOwnPostStore" to "inside AppStateStore, reached only through it",
            "RoutedBoardStore" to "inside AppStateStore, reached only through it",
            "RoutedHistoryStore" to "inside AppStateStore, reached only through it",
            "CompatSharedMigrationMarkStore" to "the mark of a migration made at the start, not asked for by a screen",
            "RoomWatchAlertLedgerStore" to "the watch alerts' ledger, written by the background check",
            "SharedPreferencesWatchAlertLedgerStore" to "the watch alerts' ledger, written by the background check",
            "FutaberGalleryStore" to "a scroll position of the picture list: a newer one replaces it",
            "OversizedSavedValueStore" to "the screens' own saved state, which lives as long as the screen",
            "ScreenScopedViewModelStore" to "the screens' view models, no data",
            "ModelStore" to "model files written under a record while they download: a cut download is taken up again or thrown away",
            "VoiceAssetStore" to "voice files written under a record while they download: a cut download is thrown away",
            "OriginalMediaStore" to "a cache of the media shown: what is cut is read again",
        )

        /** The functions of AndroidCompatibilityStore that take its lock, and how each ends when its caller is cancelled. */
        val LOCK_TAKERS = mapOf(
            "transaction" to Ends.STOPS_WITH_ITS_CALLER, // runs only in mutate and mutateThenCleanup, both on the writer (checked)
            "locked" to Ends.FINISHES,
            "resetWatchResultFailures" to Ends.FINISHES,
            "read" to Ends.STOPS_WITH_ITS_CALLER, // a read
            "closeForTest" to Ends.STOPS_WITH_ITS_CALLER, // the store's own end (its only closing)
            "backUpUserDataIfDue" to Ends.STOPS_WITH_ITS_CALLER, // the daily copy no one asked for; the next start makes it
        )

        val STORE_CLASS = Regex("""(?m)^(?:internal |public |open |abstract )*class (\w+(?:Store|Repository))\b""")

        fun file(path: String) = ProductionCode.files.first { it.path.endsWith("shared/src/main/kotlin/$path") }

        private val PUBLIC_SUSPEND = Regex("""(?m)^    (?:internal |public |override )?suspend fun (?:<[^>]*> )?(\w+)\(""")

        fun startsWith(start: String, part: String) =
            Regex("""^(= $part\b|\{ (return )?$part\b)""").containsMatchIn(start)

        /** Each public suspending function's name and what its body starts with (the functions without a body left out). */
        fun publicSuspendFunctions(text: String): List<Pair<String, String>> = PUBLIC_SUSPEND.findAll(text).mapNotNull { match ->
            val afterParameters = closing(text, match.range.last)
            var i = afterParameters + 1
            var depth = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '(' || c == '<') depth++
                if ((c == ')' || c == '>') && text[i - 1] != '-') depth--
                if (depth == 0 && (c == '=' || c == '{')) break
                if (depth == 0 && c == '\n' && !Regex("""^\s*[:=\-{.?]""").containsMatchIn(text.substring(i + 1, minOf(text.length, i + 80))) &&
                    !text.substring(afterParameters, i).contains(':')) return@mapNotNull null
                i++
            }
            match.groupValues[1] to text.substring(i, minOf(text.length, i + 60)).replace(Regex("""\s+"""), " ")
        }.toList()

        fun closing(text: String, open: Int): Int {
            var depth = 0
            for (i in open until text.length) {
                if (text[i] == '(') depth++
                if (text[i] == ')' && --depth == 0) return i
            }
            return text.length - 1
        }

        private val FUNCTION = Regex("""(?m)^    (?:private |internal |override |public )*(?:suspend )?(?:inline )?fun (?:<[^>]*> )?(\w+)\(""")

        fun functionBody(text: String, name: String): String {
            val starts = FUNCTION.findAll(text).toList()
            val index = starts.indexOfFirst { it.groupValues[1] == name }
            check(index >= 0) { "$name is not a function here" }
            val end = starts.getOrNull(index + 1)?.range?.first ?: text.length
            return text.substring(starts[index].range.first, end)
        }

        fun lockTakers(text: String): Set<String> = FUNCTION.findAll(text).map { it.groupValues[1] }.distinct()
            .filter { Regex("""\bmutex\.(withLock|lock)\b""").containsMatchIn(functionBody(text, it)) }.toSet()

        fun callers(text: String, call: String): Set<String> {
            val starts = FUNCTION.findAll(text).toList().ifEmpty {
                Regex("""(?:private )?(?:suspend )?fun (?:<[^>]*> )?(\w+)\(""").findAll(text).toList()
            }
            return starts.mapIndexedNotNull { index, start ->
                val end = starts.getOrNull(index + 1)?.range?.first ?: text.length
                val body = text.substring(start.range.last + 1, end)
                start.groupValues[1].takeIf { Regex("""(?<![\w.])""" + Regex.escape(call)).containsMatchIn(body) && it != call.removeSuffix("(") }
            }.toSet()
        }
    }
}
