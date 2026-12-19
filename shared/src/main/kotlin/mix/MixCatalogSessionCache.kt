package com.valoser.futacha.shared.mix

/**
 * What a kept catalog was fetched for: the MIX, its order, its boards in their order and the mode. The boards are the
 * whole list, never a hash of it: two different sets with the same hash used each other's catalog, so a MIX whose
 * boards were swapped within 5 minutes showed none of the new board's threads.
 */
data class MixCacheKey(val mixId: String, val order: MixOrderKind, val members: List<String>, val namespace: String = "default")

/**
 * プロセスが続く間だけ持つ一覧の入れ物。読み込みの裏の処理と画面の両方から使うので、1つずつ順に触る。
 *
 * 一覧も、取り終えた時刻も、新しく使った順に [maxEntries] 個まで。使えなくなった物（再利用の 5 分、手動更新の間隔の
 * 10 秒を過ぎた物）は、新しい物を入れる時に捨てる。まとめを消した時は [remove]、一覧を読み直した時は [retain] で、
 * 両方から除く（前は取り終えた時刻が上限なしに増え、消したまとめの分も残った）。
 */
class MixCatalogSessionCache(private val maxEntries: Int = 4) {
    private val results = LinkedHashMap<MixCacheKey, MixFetchResult>()
    private val finished = LinkedHashMap<String, Long>()

    @Synchronized
    fun get(key: MixCacheKey): MixFetchResult? {
        val v = results.remove(key) ?: return null
        results[key] = v
        return v
    }

    @Synchronized
    fun put(key: MixCacheKey, result: MixFetchResult) {
        results.remove(key)
        results.entries.removeAll { result.fetchedAt - it.value.fetchedAt !in 0 until MIX_CACHE_REUSE_MILLIS }
        results[key] = result
        while (results.size > maxEntries) results.remove(results.keys.first())
    }

    @Synchronized
    fun lastFinishedAt(mixId: String): Long? = finished[mixId]

    @Synchronized
    fun markFinished(mixId: String, at: Long) {
        finished.remove(mixId)
        finished.entries.removeAll { at - it.value !in 0 until MIX_MANUAL_REFRESH_GAP_MILLIS }
        finished[mixId] = at
        while (finished.size > maxEntries) finished.remove(finished.keys.first())
    }

    @Synchronized
    fun remove(mixId: String) {
        results.keys.removeAll { it.mixId == mixId }
        finished.remove(mixId)
    }

    /** Keeps only the MIXes in [mixIds] (the list as it reads now): a MIX deleted anywhere leaves nothing here. */
    @Synchronized
    fun retain(mixIds: Set<String>) {
        results.keys.removeAll { it.mixId !in mixIds }
        finished.keys.removeAll { it !in mixIds }
    }

    /** How many catalogs and finish times are kept (tests check the limit). */
    @Synchronized
    internal fun sizes(): Pair<Int, Int> = results.size to finished.size
}
