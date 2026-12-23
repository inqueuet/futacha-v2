package com.valoser.futacha.shared.classic

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Missing, empty and unreadable watch rules are three states. Unreadable stored rules were shown as none, exported as
 * an empty list (the restore then took it as "no rules") and replaced by any edit with the edited list alone. Now an
 * export or an edit of unreadable rules is refused and the stored value stays as it was; an edit is written only while
 * the rules it read are still stored, and a toshiaki edit only while they are still the rules shown.
 */
class StoredWatchRulesTest {
    private class Fixture(initial: Map<String, String>) {
        val preferences = MutableStateFlow(initial)
        /** Runs once, between an edit's read and its write: another change landing in between. */
        var between: (() -> Unit)? = null
        var conditionalWrites = 0
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
            when (method.name) {
                "getPreferences" -> preferences
                "savePreference" -> {
                    preferences.value += (args[0] as String to args[1] as String); Unit
                }
                "savePreferencesIfUnchanged" -> {
                    between?.also { between = null }?.invoke()
                    conditionalWrites++
                    @Suppress("UNCHECKED_CAST") val expected = args[0] as Map<String, String?>
                    @Suppress("UNCHECKED_CAST") val values = args[1] as Map<String, String?>
                    if (expected.any { (key, value) -> preferences.value[key].orEmpty() != value.orEmpty() }) false
                    else {
                        values.forEach { (key, value) -> requireValidCompatPreference(key, value!!) }
                        preferences.value = preferences.value + values.mapValues { it.value!! }
                        true
                    }
                }
                else -> error("Unexpected store call: ${method.name}")
            }
        } as ClassicStore
        val repository = ClassicWatcherRepository(store)
    }

    private val broken = mapOf(CLASSIC_WATCH_RULES_KEY to """[{"word":""", CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫")

    @Test fun missingEmptyAndUnreadableAreThreeStates() {
        assertEquals(StoredWatchRules.Read(listOf(ClassicWatchRule("猫"))), readStoredWatchRules(mapOf(CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫")))
        assertEquals(StoredWatchRules.Read(emptyList()), readStoredWatchRules(emptyMap()))
        assertEquals(StoredWatchRules.Read(emptyList()), readStoredWatchRules(mapOf(CLASSIC_WATCH_RULES_KEY to "[]")))
        for (bad in listOf("""[{"word":""", "{}", "[1]", "null", "", """[{"word":1}]""")) {
            assertEquals(StoredWatchRules.Unreadable, readStoredWatchRules(mapOf(CLASSIC_WATCH_RULES_KEY to bad)), bad)
            assertEquals(emptyList(), watchRulesToShow(mapOf(CLASSIC_WATCH_RULES_KEY to bad)), "shown and patrolled as none: $bad")
        }
    }

    @Test fun unreadableRulesAreNotExportedAsAnEmptyList() {
        val error = assertFailsWith<ClassicBackupNotMadeException> {
            encodeCompatWatchNgBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1, preferences = broken))
        }
        assertEquals(UNREADABLE_WATCH_RULES_NOTICE, error.message)
        // Empty stays empty, and a restore of it is "no rules".
        val empty = encodeCompatWatchNgBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1, preferences = mapOf(CLASSIC_WATCH_RULES_KEY to "[]")))
        assertEquals("[]", decodeCompatWatchNgBackup(empty).preferences[CLASSIC_WATCH_RULES_KEY])
        val rules = listOf(ClassicWatchRule("猫", "may-b"), ClassicWatchRule("犬", enabled = false))
        val full = encodeCompatWatchNgBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1,
            preferences = mapOf(CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(rules))))
        assertEquals(rules, watchRulesToShow(decodeCompatWatchNgBackup(full).preferences))
    }

    @Test fun anEditOfUnreadableRulesIsRefusedAndTheStoredValueStays() = runBlocking {
        val f = Fixture(broken)
        val error = assertFailsWith<IllegalStateException> { f.repository.editRules { it + ClassicWatchRule("新") } }
        assertEquals(UNREADABLE_WATCH_RULES_NOTICE, error.message)
        assertEquals(broken, f.preferences.value)
        assertFailsWith<IllegalStateException> { f.repository.editShown(emptyList()) { it.add(ClassicWatchRule("新")) } }
        assertEquals(broken, f.preferences.value)
    }

    @Test fun anEditAppliesToTheRulesStoredWhenItWrites() = runBlocking {
        val f = Fixture(mapOf(CLASSIC_WATCH_WORDS_PREFERENCE_KEY to "猫"))
        f.between = { f.preferences.value += (CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(listOf(ClassicWatchRule("犬")))) }
        f.repository.editRules { it + ClassicWatchRule("鳥") }
        assertEquals(listOf("犬", "鳥"), watchRulesToShow(f.preferences.value).map { it.word }, "the change in between is kept")
        assertEquals(2, f.conditionalWrites)
    }

    @Test fun anEditThatNeverGetsAQuietMomentIsRefused() = runBlocking {
        val f = Fixture(emptyMap())
        var n = 0
        lateinit var interfere: () -> Unit
        interfere = {
            f.preferences.value += (CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(listOf(ClassicWatchRule("他${n++}"))))
            f.between = interfere
        }
        f.between = interfere
        assertFailsWith<IllegalStateException> { f.repository.editRules { it + ClassicWatchRule("鳥") } }
        assertTrue(watchRulesToShow(f.preferences.value).none { it.word == "鳥" })
    }

    @Test fun aToshiakiEditByPositionIsMadeOnlyOnTheRulesShown() = runBlocking {
        val shown = listOf(ClassicWatchRule("猫"), ClassicWatchRule("犬"))
        val f = Fixture(mapOf(CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(listOf(ClassicWatchRule("鳥")) + shown)))
        assertFailsWith<IllegalStateException> { f.repository.editShown(shown) { it.removeAt(0) } }
        assertEquals(listOf("鳥", "猫", "犬"), watchRulesToShow(f.preferences.value).map { it.word }, "position 0 is not 猫 any more")
        val now = watchRulesToShow(f.preferences.value)
        f.repository.editShown(now) { it.removeAt(1) }
        assertEquals(listOf("鳥", "犬"), watchRulesToShow(f.preferences.value).map { it.word })
    }

    @Test fun anOldKeywordFileWithAListThatIsNotAListTellsIt() {
        val decoded = decodeCompatLegacyBackup(
            """{"strFileType":"keyword","arrCatalogExtractList":5,"arrCatalogIgnoreList":[["allboard","猫","0"],7,null],
               "arrThreadIgnoreList":["犬",{"x":1}],"arrThreadRefuseOnlyList":null}"""
        )
        assertEquals(listOf("猫"), decoded.catalogNgWords.map { it.word })
        assertEquals(listOf("犬"), decoded.threadNgWords.map { it.word })
        assertEquals(
            listOf("arrCatalogExtractList", "arrCatalogIgnoreList", "arrCatalogIgnoreList", "arrThreadIgnoreList"),
            decoded.refusedSettings,
        )
        assertEquals(emptyList(), decodeCompatLegacyBackup("""{"strFileType":"keyword"}""").refusedSettings, "absent is not refused")
    }
}
