package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatibilityImageNgManagementTest {
    @Test
    fun referenceManagerUnifiesUrlAndPhashRowsForTheCurrentSourceAndBoard() {
        val rules = listOf(
            rule("url", ClassicNgKind.CATALOG_IMAGE, "board-a", "https://img.example/src/a.jpg", 10),
            rule("phash", ClassicNgKind.CATALOG_IMAGE_PHASH, "*", "0123456789abcdef", 30, "https://img.example/src/b.jpg"),
            rule("other-board", ClassicNgKind.CATALOG_IMAGE_PHASH, "board-b", "fedcba9876543210", 40),
            rule("thread", ClassicNgKind.THREAD_IMAGE_PHASH, "board-a", "aaaaaaaaaaaaaaaa", 50),
            rule("legacy-thread", ClassicNgKind.THREAD_IMAGE_PHASH, "thread-a", "bbbbbbbbbbbbbbbb", 60)
        )

        assertEquals(
            listOf("phash", "url"),
            classicImageNgManagementRules(rules, "board-a", ClassicImageNgSource.CATALOG)
                .map(ClassicNgRule::id)
        )
        assertEquals(
            listOf("legacy-thread", "thread"),
            classicImageNgManagementRules(
                rules,
                "board-a",
                ClassicImageNgSource.THREAD,
                legacyThreadKey = "thread-a"
            ).map(ClassicNgRule::id)
        )
    }

    @Test
    fun referenceRowsUseMemoThenFilenameThenFallbackAndBoardLabels() {
        val memo = rule(
            "memo",
            ClassicNgKind.THREAD_IMAGE_PHASH,
            "*",
            "0123456789abcdef",
            1,
            "https://img.example/src/a.jpg?x=1",
            "メモ"
        )
        val filename = memo.copy(id = "filename", memo = "")
        val fallback = memo.copy(id = "fallback", imageUrl = null, memo = "")

        assertEquals("メモ", classicImageNgDisplayTitle(memo))
        assertEquals("a.jpg", classicImageNgDisplayTitle(filename))
        assertEquals("NG画像", classicImageNgDisplayTitle(fallback))
        assertEquals("全ての板", classicImageNgBoardLabel(memo, "may"))
        assertEquals("may", classicImageNgBoardLabel(memo.copy(scopeKey = "board-a"), "may"))
    }

    @Test
    fun referenceSearchUsesDisplayedTitleAndFirstUrlButNotOpaqueHash() {
        val rule = rule(
            "rule",
            ClassicNgKind.CATALOG_IMAGE_PHASH,
            "*",
            "0123456789abcdef",
            1,
            "https://img.example/src/sample.jpg",
            "ＴＥＳＴ"
        )

        assertTrue(classicImageNgMatchesSearch(rule, "test"))
        assertTrue(classicImageNgMatchesSearch(rule.copy(memo = ""), "SAMPLE.JPG"))
        assertFalse(classicImageNgMatchesSearch(rule, "0123456789abcdef"))
    }

    private fun rule(
        id: String,
        kind: ClassicNgKind,
        scope: String,
        value: String,
        createdAt: Long,
        imageUrl: String? = null,
        memo: String = ""
    ) = ClassicNgRule(
        id = id,
        kind = kind,
        scopeKey = scope,
        normalizedValue = value,
        createdAtEpochMillis = createdAt,
        imageUrl = imageUrl,
        memo = memo
    )
}
