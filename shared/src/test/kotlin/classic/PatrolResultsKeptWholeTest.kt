package com.valoser.futacha.shared.classic

import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A patrol result keeps what it was found with and what was checked of it whole:
 * - the words, each apart and never cut, so a deleted thread comes back only for a word it was not deleted with;
 * - which results a full set keeps, by a fixed order, and "new" only for what was kept;
 * - a slot holding an unreadable value is taken, never reused, and a delete never answers "removed" past it;
 * - a "gone" check newer than a catalog is never undone by that catalog arriving late.
 */
class PatrolResultsKeptWholeTest {
    private class Fixture {
        val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
            when (method.name) {
                "getPreferences" -> preferences
                "savePreferences" -> {
                    @Suppress("UNCHECKED_CAST")
                    val values = args[0] as Map<String, String?>
                    values.forEach { (key, value) -> if (value != null) requireValidCompatPreference(key, value) }
                    preferences.value = preferences.value.toMutableMap().apply {
                        values.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
                    }
                    Unit
                }
                else -> error("Unexpected store call: ${method.name}")
            }
        } as ClassicStore
    }

    private fun url(id: Int) = "https://may.2chan.net/b/res/$id.htm"
    private fun match(id: Int, at: Long, words: List<String>) = ClassicWatchMatch(
        ClassicHistoryEntry(url(id), url(id), "may-b", "虹裏", "$id", "スレ $id", contentUpdatedAtEpochMillis = at),
        isNew = false, words = words,
    )

    private suspend fun ClassicWatcherRepository.findAndDelete(id: Int, words: List<String>, at: Long) {
        recordAll(listOf(match(id, at, words)))
        val shown = load(at).single { it.history.canonicalUrl == url(id) }
        assertTrue(deleteFound(shown.found, at))
    }

    /** 45 words "a", "aa", … joined are 1,167 characters; also joined lengths 999, 1,000 and 1,001. */
    @Test fun aThreadDeletedWithManyWordsStaysOutForTheSameWords() = runBlocking {
        val many = (1..45).map { "a".repeat(it) }
        val atTheCut = listOf(999, 1_000, 1_001).map { length -> listOf("x".repeat(length - "y".length - 3), "y") }
        for (words in listOf(many) + atTheCut) {
            val repository = ClassicWatcherRepository(Fixture().store)
            repository.findAndDelete(1, words, 100)
            assertEquals(emptySet(), repository.recordAll(listOf(match(1, 200, words))), "the same ${words.joinToString("").length} characters")
            assertEquals(emptyList(), repository.load(200))
            assertEquals(setOf(url(1)), repository.recordAll(listOf(match(1, 300, words + "new"))), "a word it was not deleted with")
        }
    }

    /** A word holding the separator is one word: deleted with "a / b", the word "a" is another word. */
    @Test fun aWordHoldingTheSeparatorIsOneWord() = runBlocking {
        val one = ClassicWatcherRepository(Fixture().store)
        one.findAndDelete(1, listOf("a / b"), 100)
        assertEquals(setOf(url(1)), one.recordAll(listOf(match(1, 200, listOf("a")))))
        val two = ClassicWatcherRepository(Fixture().store)
        two.findAndDelete(1, listOf("a", "b"), 100)
        assertEquals(emptySet(), two.recordAll(listOf(match(1, 200, listOf("a")))))
    }

    /** A row an older version wrote keeps its joined words only; a cut one is never brought back by a guess. */
    @Test fun anOlderDeletedRowIsReadFromItsWordsAndACutOneStaysOut() = runBlocking {
        val json = Json { encodeDefaults = true }
        for ((keyword, back) in listOf("猫 / 犬" to false, "猫" to true, "x".repeat(999) to false, "x".repeat(1_000) to false)) {
            val fixture = Fixture()
            val older = ClassicWatchResult(ClassicHistoryEntry(url(1), url(1), "may-b", "虹裏", "1", "スレ", contentUpdatedAtEpochMillis = 100),
                keyword = keyword, insertedAtEpochMillis = 100, checkedAtEpochMillis = 100, dismissedAtEpochMillis = 150)
            fixture.preferences.value = mapOf("compat.watcher.result.0" to json.encodeToString(ClassicWatchResult.serializer(), older))
            val found = ClassicWatcherRepository(fixture.store).recordAll(listOf(match(1, 200, listOf("犬"))))
            assertEquals(if (back) setOf(url(1)) else emptySet(), found, keyword.take(20))
        }
    }

    /** A full set keeps the later found, then the greater address, whatever the order; "new" is only what it kept. */
    @Test fun aFullSetKeepsAFixedChoiceAndTellsOnlyWhatItKept() = runBlocking {
        val limit = 3
        for (count in listOf(limit + 1, limit * 2)) {
            val ids = (1..count).toList()
            val expected = ids.map(::url).sorted().takeLast(limit).toSet()
            for (order in listOf(ids, ids.reversed(), ids.shuffled(kotlin.random.Random(count)))) {
                val fixture = Fixture()
                val repository = ClassicWatcherRepository(fixture.store, maxResults = limit)
                val told = repository.recordAll(order.map { match(it, 100, listOf("猫")) })
                val kept = repository.load(100).map { it.history.canonicalUrl }.toSet()
                assertEquals(expected, kept, "$count in $order")
                assertEquals(kept, told, "new is what was kept")
            }
            // A later one outranks every earlier one; an earlier one outranks none.
            val fixture = Fixture()
            val repository = ClassicWatcherRepository(fixture.store, maxResults = limit)
            repository.recordAll(ids.take(limit).map { match(it, 100, listOf("猫")) })
            assertEquals(setOf(url(99)), repository.recordAll(listOf(match(99, 200, listOf("猫")))))
            assertEquals(emptySet(), repository.recordAll(listOf(match(0, 50, listOf("猫")))))
        }
    }

    /** An unreadable first slot and a readable next one: the new result goes to a free slot, and deletes answer truly. */
    @Test fun anUnreadableSlotIsTakenAndADeleteNeverAnswersRemovedPastIt() = runBlocking {
        val fixture = Fixture()
        val repository = ClassicWatcherRepository(fixture.store, maxResults = 3)
        repository.recordAll(listOf(match(1, 100, listOf("猫"))))
        val first = fixture.preferences.value.keys.single()
        fixture.preferences.value = mapOf("compat.watcher.result.0" to "{broken") + fixture.preferences.value.mapKeys { "compat.watcher.result.1" }
        assertEquals(setOf(url(2)), repository.recordAll(listOf(match(2, 200, listOf("猫")))))
        assertEquals("{broken", fixture.preferences.value.getValue("compat.watcher.result.0"), "never written over")
        assertEquals(setOf("compat.watcher.result.0", "compat.watcher.result.1", "compat.watcher.result.2"), fixture.preferences.value.keys)
        // Full: the unreadable one is not free and not the weakest; a later result takes a readable one's place.
        assertEquals(setOf(url(3)), repository.recordAll(listOf(match(3, 300, listOf("猫")))))
        assertEquals("{broken", fixture.preferences.value.getValue("compat.watcher.result.0"))
        // A result not among the readable rows may be the unreadable one: not "removed".
        assertFalse(repository.deleteFound(FoundPatrolResult(url(7), 100), 400))
        // A readable one is removed as before.
        val shown = repository.load(400).first()
        assertTrue(repository.deleteFound(shown.found, 400))
        check(first.isNotEmpty())
    }

    /** Gone at 200, then a catalog read at 150 arrives: still gone. A catalog of 250: alive again. */
    @Test fun aLateCatalogNeverUndoesANewerGoneCheck() = runBlocking {
        val repository = ClassicWatcherRepository(Fixture().store)
        repository.recordAll(listOf(match(1, 100, listOf("猫"))))
        repository.markChecked(repository.load(100).single(), gone = true, now = 200)
        repository.recordAll(listOf(match(1, 150, listOf("猫"))))
        repository.load(200).single().let { assertFalse(it.active); assertEquals(200, it.checkedAtEpochMillis) }
        repository.recordAll(listOf(match(1, 250, listOf("猫"))))
        repository.load(250).single().let { assertTrue(it.active); assertEquals(250, it.checkedAtEpochMillis) }
    }
}
