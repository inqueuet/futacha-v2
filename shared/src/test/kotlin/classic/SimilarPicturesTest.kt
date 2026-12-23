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

    @Test fun theSameRulesShareOneAndOtherRulesOrThresholdsDoNot() {
        val rules = listOf("00000000000000aa", "00000000000000bb")
        assertTrue(SimilarPictures.of(rules, 8) === SimilarPictures.of(rules.toList(), 8))
        assertTrue(SimilarPictures.of(rules, 8) !== SimilarPictures.of(rules, 9))
        assertTrue(SimilarPictures.of(rules, 8) !== SimilarPictures.of(rules.take(1), 8))
        assertEquals(false, SimilarPictures.of(emptyList(), 64).matches("0000000000000000"))
        assertEquals(false, SimilarPictures.of(rules, 64).matches(null))
    }
}
