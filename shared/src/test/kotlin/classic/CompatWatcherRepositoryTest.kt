package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.repo.BoardRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import com.valoser.futacha.shared.text.normalizeCompatWatchText

class CompatWatcherRepositoryTest {
    private val board = ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)
    private fun match(id: Int = 1, now: Long = 100) = ClassicWatchMatch(
        ClassicHistoryEntry("https://may.2chan.net/b/res/$id.htm", "https://may.2chan.net/b/res/$id.htm",
            board.key, board.name, "$id", "猫 $id", replyCount = id, contentUpdatedAtEpochMillis = now),
        isNew = false, words = listOf("猫")
    )

    private class Fixture(boards: List<ClassicBoard> = emptyList()) {
        val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
        val history = MutableStateFlow<List<ClassicHistoryEntry>>(emptyList())
        var savePreferencesCalls = 0
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
            when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                "getPreferences" -> preferences
                "getHistory" -> history
                "getBoards" -> MutableStateFlow(boards)
                "getTabs" -> MutableStateFlow(emptyList<ClassicTab>())
                "savePreference" -> {
                    requireValidCompatPreference(args[0] as String, args[1] as String)
                    preferences.value += (args[0] as String to args[1] as String)
                    Unit
                }
                "savePreferences" -> {
                    @Suppress("UNCHECKED_CAST")
                    val values = args[0] as Map<String, String?>
                    savePreferencesCalls++
                    values.forEach { (key, value) -> if (value != null) requireValidCompatPreference(key, value) }
                    preferences.value = preferences.value.toMutableMap().apply {
                        values.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
                    }
                    Unit
                }
                "upsertHistory" -> {
                    val entry = args[0] as ClassicHistoryEntry
                    history.value = history.value.filterNot { it.canonicalUrl == entry.canonicalUrl } + entry
                    Unit
                }
                else -> error("Unexpected store call: ${method.name}")
            }
        } as ClassicStore
    }

    @Test fun rulesMigrateScopeDisableReorderAndPersist() = runBlocking {
        val f = Fixture()
        f.preferences.value = mapOf(CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫\n犬")
        assertEquals(listOf("猫", "犬"), classicWatchWordsForBoard(f.preferences.value, "any"))
        val rules = listOf(ClassicWatchRule("犬", "other"), ClassicWatchRule("猫", board.key), ClassicWatchRule("無効", enabled = false))
        ClassicWatcherRepository(f.store).saveRules(rules)
        assertEquals(rules, watchRulesToShow(f.preferences.value))
        assertEquals(listOf("猫"), classicWatchWordsForBoard(f.preferences.value, board.key))
        assertEquals(listOf("犬"), classicWatchWordsForBoard(f.preferences.value, "other"))
        ClassicWatcherRepository(f.store).saveRules(emptyList())
        assertFalse(classicWatchEnabled(f.preferences.value))
        assertTrue(classicWatchWordsForBoard(f.preferences.value, "any").isEmpty())
    }

    @Test fun networkPolicyHonorsDisableAndWifi() {
        val p = mapOf(CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫", CLASSIC_WATCH_WIFI_KEY to "ON")
        assertFalse(classicWatchAllowed(p, false))
        assertTrue(classicWatchAllowed(p, true))
        assertFalse(classicWatchAllowed(p + (CLASSIC_WATCH_ENABLED_KEY to "OFF"), true))
    }

    @Test fun scopedRulesSurviveKeywordBackupWithoutLeakingIntoGeneralSettings() = runBlocking {
        val f = Fixture()
        val rules = listOf(ClassicWatchRule("猫", board.key, false), ClassicWatchRule("犬"))
        ClassicWatcherRepository(f.store).saveRules(rules)
        val backup = ClassicSettingsBackup(exportedAtEpochMillis = 100, preferences = f.preferences.value)
        assertEquals(rules, watchRulesToShow(decodeCompatWatchNgBackup(encodeCompatWatchNgBackup(backup)).preferences))
        assertFalse(CLASSIC_WATCH_RULES_KEY in backup.settingsOnly().preferences)
        assertTrue(CLASSIC_WATCH_RULES_KEY in backup.watchAndNgOnly().preferences)
    }

    @Test fun resultsAreIndependentDeduplicatedAndPreserveFirstDetection() = runBlocking {
        val f = Fixture()
        f.history.value = listOf(match().history)
        val r = ClassicWatcherRepository(f.store)
        assertTrue(r.record(match())) // Already-read threads still constitute a new detection.
        assertFalse(r.record(match(now = 200)))
        assertEquals(100L, r.load(200).single().insertedAtEpochMillis)
        assertEquals(200L, r.load(200).single().history.contentUpdatedAtEpochMillis)
        assertEquals("猫", r.load(200).single().keyword)
        r.record(match(2, 201))
        r.deleteShown(match().history.canonicalUrl, shownAt = 202)
        assertEquals("2", r.load(202).single().history.threadNo)
        r.deleteEveryShown(shownAt = 202)
        assertTrue(r.load(202).isEmpty())
        assertEquals(listOf(match().history), f.history.value)
    }

    // L97: a result the person deleted is remembered, so the next patrol does not record (or notify) the same
    // thread again while it is still in the catalog. New threads matching the word still appear, and
    // "すべて削除" behaves the same way.
    @Test fun aDeletedResultDoesNotComeBackFromLaterPatrolsButNewThreadsDo() = runBlocking {
        val r = ClassicWatcherRepository(Fixture().store)
        val now = System.currentTimeMillis()
        fun url(id: Int) = match(id).history.canonicalUrl
        assertEquals(setOf(url(1), url(2)), r.recordAll(listOf(match(1, now), match(2, now))))

        r.deleteShown(url(1), shownAt = now)
        assertEquals(emptySet(), r.recordAll(listOf(match(1, now + 1), match(2, now + 1))))
        assertEquals(listOf("2"), r.load(now + 1).map { it.history.threadNo })
        assertTrue(r.record(match(3, now + 2)))

        r.deleteEveryShown(shownAt = now + 2)
        assertEquals(emptySet(), r.recordAll(listOf(match(1, now + 3), match(2, now + 3), match(3, now + 3))))
        assertTrue(r.load(now + 3).isEmpty())
        assertTrue(r.record(match(4, now + 4)))
        assertEquals(listOf("4"), r.load(now + 4).map { it.history.threadNo })
    }

    @Test fun theBackgroundPatrolDoesNotRecordOrNotifyADeletedResultAgain() = runBlocking {
        val f = Fixture(listOf(board))
        val r = ClassicWatcherRepository(f.store)
        r.saveRules(listOf(ClassicWatchRule("猫", board.key)))
        val catalog = mutableListOf(CatalogItem("1", match(1).history.originalUrl, "猫のスレ", null, null, replyCount = 3))
        val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                "getCatalog", "getCatalogWithSettings" -> catalog.toList()
                "probeThread" -> ThreadPresence.ALIVE
                else -> error("Unexpected repository call: ${method.name}")
            }
        } as BoardRepository
        val now = System.currentTimeMillis()
        suspend fun patrol(at: Long) = refreshCompatTabsInBackground(f.store, repository, at, checkUpdates = false,
            checkExistence = false, checkWatchWords = true).newWatchMatches.map { it.history.threadNo }

        assertEquals(listOf("1"), patrol(now))
        r.deleteShown(match(1).history.canonicalUrl, shownAt = now)
        assertEquals(emptyList(), patrol(now + 1))
        assertTrue(r.load(now + 1).isEmpty())

        catalog += CatalogItem("2", match(2).history.originalUrl, "猫の新スレ", null, null, replyCount = 1)
        assertEquals(listOf("2"), patrol(now + 2))
        assertEquals(listOf("2"), r.load(now + 2).map { it.history.threadNo })
    }

    @Test fun aDeletionIsForgottenSevenDaysAfterItAndANewWordBringsTheThreadBack() = runBlocking {
        val r = ClassicWatcherRepository(Fixture().store)
        val url = match(1).history.canonicalUrl
        r.record(match(1, 100))
        r.deleteShown(url, shownAt = 1_000)
        assertFalse(r.record(match(1, 2_000)))
        // A word it was not deleted with (a keyword added since) is news: listed and notified again.
        assertTrue(r.record(match(1, 2_000).copy(words = listOf("猫", "犬"))))
        assertEquals(listOf("猫 / 犬" to 2_000L), r.load(2_000).map { it.keyword to it.insertedAtEpochMillis })

        r.deleteShown(url, shownAt = 3_000)
        assertFalse(r.record(match(1, 3_000 + CLASSIC_WATCH_RETENTION_MILLIS).copy(words = listOf("犬"))))
        assertTrue(r.load(3_000 + CLASSIC_WATCH_RETENTION_MILLIS).isEmpty())
        // Counted from the deletion, not from the first detection.
        assertTrue(r.record(match(1, 3_001 + CLASSIC_WATCH_RETENTION_MILLIS)))
    }

    @Test fun deletionRecordsGiveTheirSlotsToNewResultsBeforeAnyShownResult() = runBlocking {
        val r = ClassicWatcherRepository(Fixture().store)
        r.recordAll((0 until MAX_COMPAT_WATCH_RESULTS).map { match(it, 100L + it) })
        (0 until 100).forEach { r.deleteShown(match(it).history.canonicalUrl, shownAt = 1_000) }
        val added = (MAX_COMPAT_WATCH_RESULTS until MAX_COMPAT_WATCH_RESULTS + 100).map { match(it, 2_000) }
        assertEquals(100, r.recordAll(added).size)
        // The 400 results kept are all still listed, as when a deletion freed its slot.
        assertEquals((100 until MAX_COMPAT_WATCH_RESULTS + 100).map(Int::toString).toSet(),
            r.load(2_000).map { it.history.threadNo }.toSet())

        r.deleteEveryShown(shownAt = 3_000)
        assertTrue(r.load(3_000).isEmpty())
        val fresh = (1_000 until 1_000 + MAX_COMPAT_WATCH_RESULTS).map { match(it, 4_000) }
        assertEquals(MAX_COMPAT_WATCH_RESULTS, r.recordAll(fresh).size)
        assertEquals(MAX_COMPAT_WATCH_RESULTS, r.load(4_000).size)
    }

    @Test fun deletingResultsLeavesTheKeywordsAndTheirBackupsAlone() = runBlocking {
        val f = Fixture()
        val r = ClassicWatcherRepository(f.store)
        val rules = listOf(ClassicWatchRule("猫", board.key), ClassicWatchRule("犬", enabled = false))
        r.saveRules(rules)
        r.recordAll(listOf(match(1, 100), match(2, 100)))
        r.deleteShown(match(1).history.canonicalUrl, shownAt = 200)
        r.deleteEveryShown(shownAt = 300)

        assertEquals(rules, watchRulesToShow(f.preferences.value))
        val backup = ClassicSettingsBackup(exportedAtEpochMillis = 400, preferences = f.preferences.value)
        assertTrue(backup.settingsOnly().preferences.keys.none { it.startsWith("compat.watcher.result.") })
        assertEquals(setOf(CLASSIC_WATCH_RULES_KEY), backup.watchAndNgOnly().preferences.keys)
        assertEquals(rules, watchRulesToShow(decodeCompatWatchNgBackup(encodeCompatWatchNgBackup(backup)).preferences))
    }

    @Test fun expirationAndCapacityAreBounded() = runBlocking {
        val r = ClassicWatcherRepository(Fixture().store)
        r.record(match())
        assertEquals(1, r.load(100 + CLASSIC_WATCH_RETENTION_MILLIS).size)
        assertTrue(r.load(101 + CLASSIC_WATCH_RETENTION_MILLIS).isEmpty())
        repeat(MAX_COMPAT_WATCH_RESULTS + 2) { r.record(match(it, it.toLong())) }
        val loaded = r.load(1000)
        assertEquals(MAX_COMPAT_WATCH_RESULTS, loaded.size)
        assertFalse(loaded.any { it.history.threadNo == "0" || it.history.threadNo == "1" })
    }

    @Test fun concurrentWritersAndStaleProbeDoNotLoseOrResurrectResults() = runBlocking {
        val f = Fixture()
        val r = ClassicWatcherRepository(f.store)
        (1..20).map { id -> async { ClassicWatcherRepository(f.store).record(match(id)) } }.awaitAll()
        assertEquals(20, r.load(100).size)
        val checked = r.load(100).first { it.history.threadNo == "1" }
        r.record(match(1, 101))
        r.markGone(checked)
        assertTrue(r.load(101).first { it.history.threadNo == "1" }.active)
        val fresh = r.load(101).first { it.history.threadNo == "1" }
        r.markGone(fresh)
        assertFalse(r.load(101).first { it.history.threadNo == "1" }.active)
        r.deleteFound(fresh.found, now = 101)
        r.markGone(fresh)
        assertEquals(19, r.load(101).size)
    }

    @Test fun backgroundUsesScopedRulesAndConfirmsGoneWithoutTreatingNetworkFailureAsDead() = runBlocking {
        val f = Fixture(listOf(board))
        val r = ClassicWatcherRepository(f.store)
        r.saveRules(listOf(ClassicWatchRule("猫", board.key)))
        r.record(match(2, 10)); r.record(match(3, 10))
        val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                "getCatalog", "getCatalogWithSettings" -> listOf(CatalogItem("1", match().history.originalUrl, "猫のスレ", null, null, replyCount = 3))
                "probeThread" -> if ((args[0] as String).contains("/2.htm")) ThreadPresence.GONE else error("offline")
                else -> error("Unexpected repository call: ${method.name}")
            }
        } as BoardRepository
        val result = refreshCompatTabsInBackground(f.store, repository, 100, checkUpdates = false, checkExistence = false, checkWatchWords = true)
        assertEquals(1, result.newWatchMatches.size)
        assertTrue(f.history.value.isEmpty(), "巡回で閲覧履歴を作らない")
        val entries = r.load(100).associateBy { it.history.threadNo }
        assertTrue(entries.getValue("1").active)
        assertFalse(entries.getValue("2").active)
        assertTrue(entries.getValue("3").active)
        assertTrue(result.failures > 0)
        assertTrue(refreshCompatTabsInBackground(f.store, repository, 101, checkUpdates = false, checkExistence = false, checkWatchWords = true).newWatchMatches.isEmpty())
    }

    @Test fun cancelledRefreshDoesNotSwallowCancellation() = runBlocking<Unit> {
        val f = Fixture(listOf(board))
        ClassicWatcherRepository(f.store).saveRules(listOf(ClassicWatchRule("猫")))
        val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, _, _ ->
            throw CancellationException("cancel")
        } as BoardRepository
        assertFailsWith<CancellationException> {
            refreshCompatTabsInBackground(f.store, repository, 100, checkUpdates = false, checkExistence = false, checkWatchWords = true)
        }
    }

    @Test fun recordAllWritesOnceAndMatchesSequentialRecordSemantics() = runBlocking {
        val batched = Fixture()
        val sequential = Fixture()
        val matches = listOf(match(1, 100), match(2, 100), match(1, 100), match(3, 100))

        val newUrls = ClassicWatcherRepository(batched.store).recordAll(matches)
        val sequentialNew = matches.filter { ClassicWatcherRepository(sequential.store).record(it) }
            .map { it.history.canonicalUrl }.toSet()

        assertEquals(1, batched.savePreferencesCalls)
        assertEquals(sequentialNew, newUrls)
        assertEquals(
            ClassicWatcherRepository(sequential.store).load(100),
            ClassicWatcherRepository(batched.store).load(100)
        )
    }

    @Test fun expiredAndLegacyBlankResultsAreDeletedInsteadOfBlanked() = runBlocking {
        val f = Fixture()
        val r = ClassicWatcherRepository(f.store)
        r.record(match(1, 100))
        f.preferences.value += ("compat.watcher.result.499" to "")

        val later = 100 + CLASSIC_WATCH_RETENTION_MILLIS + 1
        assertTrue(r.load(later).isEmpty())
        assertTrue(f.preferences.value.keys.none { it.startsWith("compat.watcher.result.") })
    }

    @Test fun probeOutcomesAreWrittenInBatches() = runBlocking {
        val f = Fixture(listOf(board))
        val r = ClassicWatcherRepository(f.store)
        r.saveRules(listOf(ClassicWatchRule("猫", board.key)))
        r.recordAll((1..25).map { match(it, 10) })
        val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                "getCatalog", "getCatalogWithSettings" -> emptyList<CatalogItem>()
                "probeThread" -> ThreadPresence.ALIVE
                else -> error("Unexpected repository call: ${method.name}")
            }
        } as BoardRepository
        f.savePreferencesCalls = 0

        refreshCompatTabsInBackground(f.store, repository, 100, checkUpdates = false, checkExistence = false, checkWatchWords = true)

        // 25 outcomes -> batches of 10, 10 and 5, not 25 separate writes.
        assertEquals(3, f.savePreferencesCalls)
        assertTrue(r.load(100).all { it.checkedAtEpochMillis == 100L })
    }

    @Test fun sharedRefreshSkipsWatchWithinTheIntervalAndResumesAfterIt() = runBlocking {
        val f = Fixture(listOf(board))
        ClassicWatcherRepository(f.store).saveRules(listOf(ClassicWatchRule("猫", board.key)))
        var catalogRequests = 0
        val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                "getCatalog", "getCatalogWithSettings" -> { catalogRequests++; emptyList<CatalogItem>() }
                else -> error("Unexpected repository call: ${method.name}")
            }
        } as BoardRepository

        refreshSharedFeatures(f.store, repository, isWifiConnected = true)
        assertEquals(2, catalogRequests) // new and old order
        val stored = f.preferences.value.getValue(CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE)
        // Epoch seconds, like the other stored check times.
        assertTrue(stored.toLong() < 100_000_000_000L)

        // The foreground loop ticks every minute and after every return to the app.
        refreshSharedFeatures(f.store, repository, isWifiConnected = true)
        assertEquals(2, catalogRequests)

        f.preferences.value += (CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE to
            classicForegroundLastCheckStoredValue(System.currentTimeMillis() - CLASSIC_WATCH_INTERVAL_MILLIS - 1_000L))
        refreshSharedFeatures(f.store, repository, isWifiConnected = true)
        assertEquals(4, catalogRequests)
    }

    @Test fun sharedRefreshNotifiesRecordedWatchMatchesOnceAndHonorsNotifyOff() = runBlocking {
        suspend fun run(notifyOff: Boolean): List<List<ClassicWatchMatch>> {
            val f = Fixture(listOf(board))
            ClassicWatcherRepository(f.store).saveRules(listOf(ClassicWatchRule("猫", board.key)))
            if (notifyOff) f.preferences.value += (CLASSIC_WATCH_NOTIFY_KEY to "OFF")
            val repository = Proxy.newProxyInstance(BoardRepository::class.java.classLoader, arrayOf(BoardRepository::class.java)) { _, method, _ ->
                when (method.name) {
                "getCatalogFetchSettings" -> com.valoser.futacha.shared.model.CatalogFetchSettings()
                    "getCatalog", "getCatalogWithSettings" -> listOf(CatalogItem("7", "https://may.2chan.net/b/res/7.htm", "猫スレ", null, null, replyCount = 1))
                    "probeThread" -> ThreadPresence.ALIVE
                    else -> error("Unexpected repository call: ${method.name}")
                }
            } as BoardRepository
            val notified = mutableListOf<List<ClassicWatchMatch>>()
            refreshSharedFeatures(f.store, repository, isWifiConnected = true, onNewMatches = { notified += it })
            return notified
        }
        val notified = run(notifyOff = false)
        // Delivered from the recording callback, not a second time from the final result.
        assertEquals(listOf("https://may.2chan.net/b/res/7.htm"), notified.flatten().map { it.history.canonicalUrl })
        assertTrue(run(notifyOff = true).isEmpty())
    }

    @Test fun matchingFoldsAsciiAndVoicedHalfwidthKana() {
        assertEquals(normalizeCompatWatchText("1 ガンダム"), normalizeCompatWatchText("① ｶﾞﾝﾀﾞﾑ"))
        val matches = collectCompatWatchMatches(board,
            listOf(CatalogItem("1", match().history.originalUrl, "ＡＢＣ ガンダム", null, null, replyCount = 0)),
            listOf("abc", "ｶﾞﾝﾀﾞﾑ"), emptyList(), 100)
        assertEquals("abc / ｶﾞﾝﾀﾞﾑ", matches.single().keyword)
    }
}
