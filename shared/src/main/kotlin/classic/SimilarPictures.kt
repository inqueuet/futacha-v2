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
class SimilarPictures internal constructor(values: Collection<String>, private val threshold: Int) {
    private val ruleHashes = values.distinct()
    private val answers = ConcurrentHashMap<String, Boolean>()
    private val compared = AtomicInteger()

    /** How many hashes were compared with the rules (not answered from memory), for the tests. */
    internal val comparedHashes: Int get() = compared.get()

    /** Whether [hash] is within the threshold of a rule's. A long list is judged by [idsLike], off the main thread. */
    fun matches(hash: String?): Boolean {
        if (hash == null || ruleHashes.isEmpty()) return false
        answers[hash]?.let { return it }
        compared.incrementAndGet()
        val answer = ruleHashes.any { ClassicImagePhash.isSimilar(hash, it, threshold) }
        if (answers.size >= MOST_REMEMBERED) answers.clear()
        answers[hash] = answer
        return answer
    }

    /** The ids of [hashes] (id to hash) whose picture matches, judged off the main thread. */
    suspend fun idsLike(hashes: Map<String, String>): Set<String> =
        if (ruleHashes.isEmpty() || hashes.isEmpty()) emptySet()
        else withContext(AppDispatchers.parsing) { hashes.filterValues(::matches).keys.toSet() }

    companion object {
        /** More hashes than any list has; past it the answers are worked out again. */
        private const val MOST_REMEMBERED = 20_000
        private const val MOST_KEPT = 16
        private val kept = object : LinkedHashMap<Pair<List<String>, Int>, SimilarPictures>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<List<String>, Int>, SimilarPictures>?) = size > MOST_KEPT
        }

        /** The one for these rules' hashes ([values]) and [threshold], with what it already knows. */
        fun of(values: Collection<String>, threshold: Int): SimilarPictures = synchronized(kept) {
            kept.getOrPut(values.toList() to threshold) { SimilarPictures(values, threshold) }
        }

        fun ofRules(rules: Collection<ClassicNgRule>, threshold: Int): SimilarPictures = of(rules.map { it.normalizedValue }, threshold)
    }
}
