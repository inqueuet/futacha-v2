package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatibilityCatalogNgManagementTest {
    @Test
    fun referenceManagersIncludeRulesWrittenByOldAndCurrentFutachaSchemas() {
        assertEquals(
            setOf(ClassicNgKind.CATALOG_REFUSE, ClassicNgKind.CATALOG_THREAD),
            classicCatalogManagementKinds(ClassicNgKind.CATALOG_REFUSE)
        )
        assertEquals(
            setOf(ClassicNgKind.CATALOG_IGNORE, ClassicNgKind.CATALOG_WORD),
            classicCatalogManagementKinds(ClassicNgKind.CATALOG_IGNORE)
        )
    }

    @Test
    fun referenceManagersFilterByBoardAndUseTheReferenceOrdering() {
        val rules = listOf(
            rule("ref-old", ClassicNgKind.CATALOG_REFUSE, "board-a", "https://example/res/1.htm", 1, "古い"),
            rule("ref-new", ClassicNgKind.CATALOG_THREAD, "board-a", "2", 9, "新しい"),
            rule("ref-other", ClassicNgKind.CATALOG_REFUSE, "board-b", "https://example/res/3.htm", 20),
            rule("word-z", ClassicNgKind.CATALOG_IGNORE, "board-a", "zebra", 5, "Ｚｅｂｒａ"),
            rule("word-a", ClassicNgKind.CATALOG_WORD, "*", "apple", 2, "Apple"),
            rule("word-other", ClassicNgKind.CATALOG_IGNORE, "board-b", "banana", 8)
        )

        assertEquals(
            listOf("ref-new", "ref-old"),
            classicCatalogManagementRules(rules, "board-a", ClassicNgKind.CATALOG_REFUSE).map(ClassicNgRule::id)
        )
        assertEquals(
            listOf("word-a", "word-z"),
            classicCatalogManagementRules(rules, "board-a", ClassicNgKind.CATALOG_IGNORE).map(ClassicNgRule::id)
        )
    }

    @Test
    fun referenceRowsPreserveTypedWordsAndShowRefuseTitleWithUrl() {
        val word = rule("word", ClassicNgKind.CATALOG_IGNORE, "*", "test", 1, "Ｔｅｓｔ")
        val refuse = rule(
            "refuse",
            ClassicNgKind.CATALOG_REFUSE,
            "board-a",
            "https://may.2chan.net/b/res/123.htm",
            2,
            "題名"
        )

        assertEquals("Ｔｅｓｔ", classicCatalogManagementDisplayValue(word))
        assertEquals("題名\nhttps://may.2chan.net/b/res/123.htm", classicCatalogRefuseDisplayText(refuse))
    }

    @Test
    fun duplicateDetectionMatchesReferenceCaseAndWidthFolding() {
        val rules = listOf(rule("word", ClassicNgKind.CATALOG_IGNORE, "*", "test", 1, "ＴＥＳＴ"))

        assertTrue(hasCompatCatalogManagementDuplicate(rules, "Ｔｅｓｔ"))
        assertFalse(hasCompatCatalogManagementDuplicate(rules, "Ｔｅｓｔ", excludingRuleId = "word"))
        assertFalse(hasCompatCatalogManagementDuplicate(rules, "different"))
    }

    @Test
    fun deleteAllRemovesOnlyTheListedRulesOfThisBoard() {
        // audit2 S17B-01: 「全て削除」 for board-a removed board-b's rules of the same kind too.
        val rules = listOf(
            rule("ignore-a", ClassicNgKind.CATALOG_IGNORE, "board-a", "a", 1),
            rule("word-all", ClassicNgKind.CATALOG_WORD, "*", "all", 2),
            rule("ignore-b", ClassicNgKind.CATALOG_IGNORE, "board-b", "b", 3),
            rule("word-b", ClassicNgKind.CATALOG_WORD, "board-b", "bb", 4),
            rule("extract-a", ClassicNgKind.CATALOG_EXTRACT, "board-a", "watch", 5)
        )
        val listed = classicCatalogManagementRules(rules, "board-a", ClassicNgKind.CATALOG_IGNORE)

        assertEquals(
            setOf("ignore-a", "word-all"),
            classicCatalogBulkDeleteIds(listed, "board-a", ClassicNgKind.CATALOG_IGNORE).toSet()
        )
        // A stale list that somehow holds another board's or another kind's rule still leaves it alone.
        assertEquals(
            listOf("ignore-a"),
            classicCatalogBulkDeleteIds(
                listOf(rules[0], rules[2], rules[4]),
                "board-a",
                ClassicNgKind.CATALOG_IGNORE
            )
        )
    }

    private fun rule(
        id: String,
        kind: ClassicNgKind,
        scope: String,
        value: String,
        createdAt: Long,
        memo: String = ""
    ) = ClassicNgRule(
        id = id,
        kind = kind,
        scopeKey = scope,
        normalizedValue = value,
        createdAtEpochMillis = createdAt,
        memo = memo
    )
}
