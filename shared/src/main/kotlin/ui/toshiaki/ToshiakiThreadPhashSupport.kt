package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext

/** postNo -> the known hashes of its pictures, from the persisted cache only (no fetch). */
internal suspend fun loadStoredCompatThreadImagePhashes(
    store: ClassicStore?,
    posts: List<ClassicPostSnapshot>
): Map<String, List<String>> {
    if (store == null || posts.isEmpty()) return emptyMap()
    val idsByUrl = toshiakiImagePhashIdsByUrl(posts, keyByMediaUrl = false)
    val known = lookUpImagePhashes(idsByUrl.keys.map { it to it }, storedImagePhashReader(store, "CompatThreadPhash")).known
    return withContext(AppDispatchers.parsing) {
        val hashes = HashMap<String, MutableList<String>>()
        for ((url, hash) in known) for (postNo in idsByUrl.getValue(url)) hashes.getOrPut(postNo) { mutableListOf() } += hash
        hashes
    }
}

/**
 * postNo -> pHashes for a swipe-neighbor thread preview, read from the persisted
 * hash cache only (no network). The active thread's map is keyed by its own
 * post numbers and must not be reused for another thread (E10).
 */
@Composable
internal fun rememberCompatNeighborStoredImagePhashes(
    store: ClassicStore?,
    snapshot: ClassicThreadSnapshot?,
    ngRules: List<ClassicNgRule>
): Map<String, List<String>>? {
    val enabled = remember(ngRules) { ngRules.any { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH } }
    var hashes by remember(snapshot?.tabKey, snapshot?.revision, enabled) {
        mutableStateOf<Map<String, List<String>>?>(if (enabled) null else emptyMap())
    }
    LaunchedEffect(snapshot?.tabKey, snapshot?.revision, enabled, store) {
        val posts = snapshot?.posts
        hashes = if (!enabled || posts == null) emptyMap() else loadStoredCompatThreadImagePhashes(store, posts)
    }
    return hashes
}
