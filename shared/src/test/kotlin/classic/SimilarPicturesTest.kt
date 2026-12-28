package com.valoser.futacha.shared.classic

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Remembering the answers changes how often a picture is compared, never what is hidden. */
class SimilarPicturesTest {
    private fun Random.hash() = nextLong().toULong().toString(16).padStart(16, '0')

    /** [hash] with [bits] of its bits turned over. */
    private fun Random.near(hash: String, bits: Int): String {
        var value = hash.toULong(16)
        (0 until 64).shuffled(this).take(bits).forEach { value = value xor (1uL shl it) }
        return value.toString(16).padStart(16, '0')
    }

    @Test fun theAnswersAreThoseOfComparingEveryPictureWithEveryRule() = runBlocking {
        val random = Random(20261223)
        repeat(60) { round ->
            val rules = List(random.nextInt(0, 12)) { random.hash() }
            val threshold = random.nextInt(-3, 20)
            val hashes = (1..random.nextInt(1, 120)).associate { id ->
                "$id" to if (rules.isEmpty() || random.nextBoolean()) random.hash() else random.near(rules.random(random), random.nextInt(0, 24))
            }
            val one = SimilarPictures(rules, threshold)
            fun before(list: Map<String, String>) = list.filterValues { hash -> rules.any { ClassicImagePhash.isSimilar(hash, it, threshold) } }.keys
            // As the hashes arrive, group by group, and once more over the whole list.
            for (size in (0..hashes.size step 16) + hashes.size) {
                val arrived = hashes.entries.take(size).associate { it.key to it.value }
                assertEquals(before(arrived), one.idsLike(arrived), "round $round, $size arrived, threshold $threshold")
            }
            assertEquals(before(hashes), hashes.filterValues(one::matches).keys)
        }
    }

    @Test fun eachPictureIsComparedOnceHoweverOftenTheListIsJudged() = runBlocking {
        val random = Random(7)
        val similar = SimilarPictures(List(50) { random.hash() }, 8)
        val hashes = (1..300).associate { "$it" to random.hash() }
        for (size in 16..300 step 16) { val _ = similar.idsLike(hashes.entries.take(size).associate { it.key to it.value }) }
        val _ = similar.idsLike(hashes)
        assertEquals(300, similar.comparedHashes)
    }

    @Test fun aTrimmedFormAddsPicturesNearItAndNeverPastItsOwnLimit() {
        val random = Random(20261226)
        repeat(300) {
            val whole = random.hash()
            val trimmed = List(3) { random.hash() }
            val threshold = random.nextInt(0, 17)
            val picture = random.near(trimmed.random(random), random.nextInt(0, 20))
            val expected = ClassicImagePhash.isSimilar(picture, whole, threshold) ||
                threshold > 0 && trimmed.any { ClassicImagePhash.isSimilar(picture, it, minOf(threshold, SimilarPictures.MOST_FOR_TRIMMED)) }
            assertEquals(expected, SimilarPictures(listOf(whole), threshold, trimmed).matches(picture), "$whole $trimmed $threshold $picture")
        }
        // 「0：同一画像」 asks for the same picture only, and a rule made before has no trimmed forms.
        assertEquals(false, SimilarPictures(listOf("00000000000000ff"), 0, listOf("ffff000000000000")).matches("ffff000000000000"))
        val rule = ClassicNgRule("r", ClassicNgKind.CATALOG_IMAGE_PHASH, "*", "00000000000000ff", 0L)
        assertEquals(false, SimilarPictures.ofRules(listOf(rule), 8).matches("ffff000000000000"))
        assertTrue(SimilarPictures.ofRules(listOf(rule.copy(trimmedHashes = listOf("ffff000000000000"))), 8).matches("ffff000000000000"))
    }

    @Test fun aPostIsHiddenByATrimmedFormOfAThreadRule() {
        val rule = ClassicNgRule("r", ClassicNgKind.THREAD_IMAGE_PHASH, "*", "00000000000000ff", 0L, trimmedHashes = listOf("ffff000000000000"))
        val index = buildCompatThreadNgRuleIndex(listOf(rule), "tab")
        assertTrue(index.similarPictures(8).matches("ffff000000000001"))
        assertEquals(false, index.similarPictures(0).matches("ffff000000000000"))
        assertTrue(index.similarPictures(8) === index.similarPictures(8))
    }

    @Test fun theSameRulesShareOneAndOtherRulesOrThresholdsDoNot() {
        val rules = listOf("00000000000000aa", "00000000000000bb")
        assertTrue(SimilarPictures.of(rules, 8) === SimilarPictures.of(rules.toList(), 8))
        assertTrue(SimilarPictures.of(rules, 8) !== SimilarPictures.of(rules, 9))
        assertTrue(SimilarPictures.of(rules, 8) !== SimilarPictures.of(rules.take(1), 8))
        assertEquals(false, SimilarPictures.of(emptyList(), 64).matches("0000000000000000"))
        assertEquals(false, SimilarPictures.of(rules, 64).matches(null))
    }
}
