package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.SimilarPictures
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.toshiaki.ImagePhashFetch
import com.valoser.futacha.shared.ui.toshiaki.findImagePhashes
import com.valoser.futacha.shared.ui.toshiaki.resolveCompatCatalogPhashUrl

/** What finding the look-alike pictures of one board's catalog needs. */
internal data class CatalogPictureNgSource(
    val boardUrl: String,
    /** The look-alike picture rules of every mode that apply to the board. */
    val phashRules: List<ClassicNgRule>,
    val threshold: Int,
    /** Null: no pictures are read, and nothing is hidden. */
    val client: FutachaHttp?,
    /** Where the hashes are kept between runs (the cache the modes share); null keeps them in memory only. */
    val store: ClassicStore?,
)

/**
 * The threads whose picture looks like a registered NG image, found by hashing the pictures: the ones already known
 * first, then the rest as they arrive, so threads vanish from the list as hashes come in. One part for ふたばー風 and
 * ふたったー風. [initial] is shown until the first are found (a catalog opened again over the list it had).
 */
@Composable
internal fun rememberCatalogPhashHiddenIds(
    items: List<CatalogItem>,
    source: CatalogPictureNgSource,
    repository: BoardRepository,
    tag: String,
    initial: Set<String> = emptySet(),
): State<Set<String>> {
    val cachedImageLoader = com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader.current
    return produceState(initial, items, source.phashRules, source.threshold, source.client, source.store) {
        val client = source.client
        if (source.phashRules.isEmpty() || client == null) {
            value = emptySet()
            return@produceState
        }
        val thumbnails = items.associate { it.id to it.thumbnailUrl }
        val similar = SimilarPictures.ofRules(source.phashRules, source.threshold)
        findImagePhashes(client, source.store, tag, futaberCatalogPhashCandidates(items),
            fetch = ImagePhashFetch(
                cachedImageLoader = cachedImageLoader,
                fallbackImageUrl = thumbnails::get,
                resolveMissingUrl = { id -> resolveCompatCatalogPhashUrl(thumbnails[id]) { repository.fetchOpImageUrl(source.boardUrl, id) } },
            ),
        ) { found -> value = similar.idsLike(found.hashes) }
    }
}
