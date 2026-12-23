package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.normalizeCompatSearchText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatibilityThreadNgManagementTest {
    @Test
    fun headerManagerIncludesPreviouslyWrittenPostNumberAndPosterIdentityRules() {
        assertEquals(
            setOf(
                ClassicNgKind.THREAD_REFUSE,
                ClassicNgKind.THREAD_POST_NO,
                ClassicNgKind.THREAD_POSTER_ID
            ),
            classicThreadReferenceKinds(ClassicNgKind.THREAD_REFUSE)
        )
        assertEquals(
            setOf(ClassicNgKind.THREAD_IGNORE),
            classicThreadReferenceKinds(ClassicNgKind.THREAD_IGNORE)
        )
    }

    @Test
    fun referenceManagersShowGlobalAndCurrentThreadRulesInDisplayedWordOrder() {
        val rules = listOf(
            rule("z", ClassicNgKind.THREAD_REFUSE, "thread-a", "zebra", "Ｚｅｂｒａ"),
            rule("a", ClassicNgKind.THREAD_POST_NO, "*", "12"),
            rule("other", ClassicNgKind.THREAD_REFUSE, "thread-b", "hidden"),
            rule("body", ClassicNgKind.THREAD_IGNORE, "thread-a", "apple", "Apple")
        )

        assertEquals(
            listOf("a", "z"),
            classicThreadReferenceRules(rules, "thread-a", ClassicNgKind.THREAD_REFUSE)
                .map(ClassicNgRule::id)
        )
        assertEquals("No.12", classicThreadReferenceDisplayValue(rules[1]))
        assertEquals(
            listOf("body"),
            classicThreadReferenceRules(rules, "thread-a", ClassicNgKind.THREAD_IGNORE)
                .map(ClassicNgRule::id)
        )
    }

    @Test
    fun editorUsesReferenceTrimmingLengthForbiddenWordsAndDuplicateScopeRules() {
        assertEquals("12345678901234567890", cleanCompatThreadReferenceWord("　123456789012345678901　"))
        assertTrue(isCompatThreadRefuseForbidden("　無題　"))
        assertFalse(isCompatThreadRefuseForbidden("無題ではない"))
        val rules = listOf(
            rule("global", ClassicNgKind.THREAD_REFUSE, "*", "test", "ＴＥＳＴ"),
            rule("local", ClassicNgKind.THREAD_IGNORE, "thread-a", "body", "ＢＯＤＹ")
        )

        assertTrue(
            hasCompatThreadReferenceDuplicate(
                rules,
                ClassicNgKind.THREAD_REFUSE,
                "Test",
                globalScope = false
            ),
            "ThreadRefuse manual add compares the word across both scopes"
        )
        assertFalse(
            hasCompatThreadReferenceDuplicate(
                rules,
                ClassicNgKind.THREAD_IGNORE,
                "body",
                globalScope = true
            ),
            "ThreadIgnore permits the same word in the other scope"
        )
        assertTrue(
            hasCompatThreadReferenceDuplicate(
                rules,
                ClassicNgKind.THREAD_IGNORE,
                "body",
                globalScope = false
            )
        )
    }

    @Test
    fun longPressRegistrationUsesRawReferenceRowsAndReferenceTables() {
        val post = ClassicPostSnapshot(
            position = 0,
            postNo = "123",
            author = "作者",
            subject = "題名",
            timestamp = "08/25 12:00 IP:192.0.2.1",
            posterId = "ID:AbCd",
            messageHtml = "本文のとても長い一行1234567890<br>&gt;&gt;100<br>削除されました"
        )

        assertEquals(
            listOf(
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_REFUSE, "題名"),
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_REFUSE, "作者"),
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_REFUSE, "ID:AbCd"),
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_REFUSE, "IP:192.0.2.1"),
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_REFUSE, "No.123"),
                ClassicThreadNgRegistrationCandidate(ClassicNgKind.THREAD_IGNORE, "本文のとても長い一行1234567890".take(20))
            ),
            classicReferenceThreadNgCandidates(post)
        )
    }

    /** Every line NG登録 offers of a post hides that post once registered, and a post that shares none of them stays. */
    @Test
    fun everyLineOfferedForRegistrationHidesThePostItWasTakenFrom() {
        val post = ClassicPostSnapshot(
            position = 0, postNo = "123", author = "作者", subject = "題名", mail = "sage",
            timestamp = "08/25 12:00 IP:192.0.2.1", posterId = "ID:AbCd",
            messageHtml = "本文のとても長い一行1234567890<br>二行目"
        )
        val others = listOf("12", "1234", "1230").map {
            ClassicPostSnapshot(position = 1, postNo = it, timestamp = "08/25 12:01", messageHtml = "別の話")
        }
        val offered = classicReferenceThreadNgCandidates(post)
        assertEquals(7, offered.size)
        for (scope in listOf("thread", "*")) offered.forEach { candidate ->
            val stored = cleanCompatThreadReferenceWord(candidate.value, maxLength = 0).let(::normalizeCompatSearchText)
            val rules = listOf(rule("one", candidate.kind, scope, stored, candidate.value))
            assertEquals(true, post.matchesCompatThreadNg(rules, "thread"), "$candidate hides nothing")
            others.forEach { assertEquals(false, it.matchesCompatThreadNg(rules, "thread"), "$candidate hides No.${it.postNo}") }
            // The thread screens' own way, with and without what was remembered from the run before.
            val index = buildCompatThreadNgRuleIndex(rules, "thread")
            val first = filterCompatThreadPostsCached(listOf(post) + others, true, index)
            assertEquals(others, first.posts, "$candidate")
            assertEquals(others, filterCompatThreadPostsCached(listOf(post) + others, true, index, previous = first.cache).posts, "$candidate")
        }
    }

    private fun rule(
        id: String,
        kind: ClassicNgKind,
        scope: String,
        value: String,
        memo: String = ""
    ) = ClassicNgRule(id, kind, scope, value, 1L, memo = memo)
}
