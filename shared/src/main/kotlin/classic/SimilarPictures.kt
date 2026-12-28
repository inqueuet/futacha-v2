package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.AppDispatchers
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.withContext

/**
 * Whether a picture looks like one a picture-NG rule names: the one place a hash is compared with the rules' hashes
 * (`ImagePhashLookupArchitectureTest`). Each hash is compared with the rules once and its answer remembered, so a list
 * judged again as its pictures arrive compares only the new ones; before, every group of 16 compared every picture with
 * every rule from the start, and on the main thread in ふたばー風's and ふたったー風's catalogs.
 *
 * Get one with [of]: the same rules and threshold give the same one back, wherever it is asked.
 */
class SimilarPictures internal constructor(
    values: Collection<String>,
    threshold: Int,
    /** The rules' `trimmedHashes`: a picture near one of them is a trimmed copy. */
    trimmed: Collection<String> = emptyList()
) {
    private val whole = RuleHashes(values, threshold.coerceIn(ClassicImagePhash.MIN_THRESHOLD, ClassicImagePhash.MAX_THRESHOLD))
    // 0 asks for the same picture only. Past MOST_FOR_TRIMMED, 22 hashes for a rule would start to meet other pictures.
    private val trims = RuleHashes(if (threshold <= 0) emptyList() else trimmed, threshold.coerceIn(ClassicImagePhash.MIN_THRESHOLD, MOST_FOR_TRIMMED))
    private val answers = ConcurrentHashMap<String, Boolean>()
    private val compared = AtomicInteger()

    /** How many hashes were compared with the rules (not answered from memory), for the tests. */
    internal val comparedHashes: Int get() = compared.get()

    /** Whether [hash] is within the threshold of a rule's. A long list is judged by [idsLike], off the main thread. */
    fun matches(hash: String?): Boolean {
        if (hash == null || whole.isEmpty) return false
        answers[hash]?.let { return it }
        compared.incrementAndGet()
        val answer = whole.anyNear(hash) || trims.anyNear(hash)
        if (answers.size >= MOST_REMEMBERED) answers.clear()
        answers[hash] = answer
        return answer
    }

    /** The ids of [hashes] (id to hash) whose picture matches, judged off the main thread. */
    suspend fun idsLike(hashes: Map<String, String>): Set<String> =
        if (whole.isEmpty || hashes.isEmpty()) emptySet()
        else withContext(AppDispatchers.parsing) { hashes.filterValues(::matches).keys.toSet() }

    /** Hashes to compare with, kept as numbers: a rule has up to 23 of them. */
    private class RuleHashes(values: Collection<String>, private val threshold: Int) {
        private val numbers: LongArray
        private val others: List<String>

        init {
            val (hashes, rest) = values.distinct().partition(::isValidCompatImagePhash)
            numbers = hashes.map(::asNumber).distinct().toLongArray()
            others = rest
        }

        val isEmpty: Boolean get() = numbers.isEmpty() && others.isEmpty()

        fun anyNear(hash: String): Boolean {
            if (isValidCompatImagePhash(hash)) {
                val number = asNumber(hash)
                if (numbers.any { (it xor number).countOneBits() <= threshold }) return true
            }
            return others.any { ClassicImagePhash.isSimilar(hash, it, threshold) }
        }

        private fun asNumber(hash: String): Long = hash.fold(0L) { made, digit -> (made shl 4) or digit.digitToInt(16).toLong() }
    }

    companion object {
        /** Measured on 150 different pictures: no two met within 10 this way, some did from 12. */
        const val MOST_FOR_TRIMMED = 10
        /** More hashes than any list has; past it the answers are worked out again. */
        private const val MOST_REMEMBERED = 20_000
        private const val MOST_KEPT = 16
        private data class Key(val values: List<String>, val threshold: Int, val trimmed: List<String>)
        private val kept = object : LinkedHashMap<Key, SimilarPictures>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, SimilarPictures>?) = size > MOST_KEPT
        }

        /** The one for these rules' hashes ([values], and [trimmed]) and [threshold], with what it already knows. */
        fun of(values: Collection<String>, threshold: Int, trimmed: Collection<String> = emptyList()): SimilarPictures = synchronized(kept) {
            kept.getOrPut(Key(values.toList(), threshold, trimmed.toList())) { SimilarPictures(values, threshold, trimmed) }
        }

        fun ofRules(rules: Collection<ClassicNgRule>, threshold: Int): SimilarPictures =
            of(rules.map { it.normalizedValue }, threshold, rules.flatMap { it.trimmedHashes })
    }
}
