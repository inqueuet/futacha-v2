package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.flow.first

/**
 * Gives the picture-NG rules registered before the trimmed forms were made ([ClassicNgRule.trimmedHashes]) theirs, when the
 * very picture they were registered from is met in a list: only then can the forms be made, and the address a rule keeps is
 * usually gone from the board. Each rule is tried once while the app runs, and one that cannot be filled stays as it was.
 */
internal class OldPictureRules {
    private val tried = HashSet<String>()

    @Synchronized private fun takeTurn(ruleId: String): Boolean = tried.add(ruleId)

    /** [hashByUrl]: the pictures a list was just judged by. [otherUrl]: where else the picture may be (its thumbnail). */
    suspend fun complete(
        httpClient: FutachaHttp, store: ClassicStore, hashByUrl: Map<String, String>, cachedImageLoader: coil3.ImageLoader?,
        otherUrl: (String) -> String?,
    ) {
        if (hashByUrl.isEmpty()) return
        val _ = runSuspendCatchingPreservingCancellation {
            val old = store.ngRules.first().filter { it.isOldPictureRule() }
            if (old.isEmpty()) return@runSuspendCatchingPreservingCancellation
            val urlByHash = hashByUrl.entries.associate { (url, hash) -> hash to url }
            for (rule in old) {
                // The same hash, not a near one: a look-alike is another picture, and its forms would hide others still.
                val url = urlByHash[rule.normalizedValue] ?: continue
                if (!takeTurn(rule.id)) continue
                val trimmed = fetchTrimmedPictureHashes(httpClient, rule.normalizedValue, listOf(url, otherUrl(url)), cachedImageLoader)
                if (trimmed.isNotEmpty()) store.fillTrimmedHashes(rule.id, trimmed)
            }
        }.onFailure { Logger.w("OldPictureRules", "A picture rule was left without its trimmed forms (${it::class.simpleName})") }
    }

    private fun ClassicNgRule.isOldPictureRule(): Boolean =
        trimmedHashes.isEmpty() && (kind == ClassicNgKind.THREAD_IMAGE_PHASH || kind == ClassicNgKind.CATALOG_IMAGE_PHASH)
}

internal val oldPictureRules = OldPictureRules()
