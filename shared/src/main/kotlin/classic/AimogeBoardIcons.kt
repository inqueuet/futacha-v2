package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The あいもげ board icons (`/boards` `presentation.imageUrl`, nijiurachan.net over https only), keyed by the
 * canonical board URL. Learned when the add-board list is read and kept in the shared store, so the board lists of
 * ふたちゃ and としあき(仮) can show them without reading `/boards` again. Futaba boards have none.
 */
object AimogeBoardIcons {
    const val PREFERENCE_KEY = "compat.aimoge.boardIcons"
    private val _icons = MutableStateFlow<Map<String, String>>(emptyMap())
    val icons: StateFlow<Map<String, String>> = _icons.asStateFlow()
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    @kotlin.concurrent.Volatile private var loaded = false
    /** The store the host loaded from; learned icons are saved there. */
    @kotlin.concurrent.Volatile private var savedTo: ClassicStore? = null
    private val loadLock = kotlinx.coroutines.sync.Mutex()

    /** The icons of [boards] (others kept); returns the value to save. */
    fun learn(boards: List<AimogeBoardInfo>): String {
        val learned = boards.mapNotNull { b -> b.iconUrl?.takeIf(::isSafeIcon)?.let { b.url to it } }
        val next = _icons.updateAndGet { it + learned }
        return Json.encodeToString(serializer, next)
    }

    suspend fun learnAndSave(store: ClassicStore?, boards: List<AimogeBoardInfo>) {
        val text = learn(boards)
        // Learned again from the next board list when not saved.
        val _ = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { (store ?: savedTo)?.savePreference(PREFERENCE_KEY, text) }
    }

    /** Reads the saved icons once per process; "loaded" is set only after a finished read (a cancel reads again). */
    suspend fun load(store: ClassicStore) {
        savedTo = store
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            val text = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { store.loadPreference(PREFERENCE_KEY) }.getOrNull()
            val saved = text?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }
            if (saved != null) _icons.update { saved.filterValues(::isSafeIcon) + it }
            loaded = true
        }
    }

    /** The icon of [boardUrl], or null (Futaba boards, unknown boards, あいもげ off). */
    fun iconOf(boardUrl: String, icons: Map<String, String>): String? {
        if (!AimogeAvailability.sitesEnabled) return null
        val canonical = aimogeBoardOnlyShapeOf(boardUrl) ?: return null
        return icons[canonical]
    }

    internal fun isSafeIcon(url: String): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "nijiurachan.net" || host.endsWith(".nijiurachan.net")
    }

    /** Forgets [store] as the save target when it is closed (test teardown), so a later save never goes to a closed store. */
    fun detachStore(store: ClassicStore) { if (savedTo === store) savedTo = null }

    internal fun resetForTest() { _icons.value = emptyMap(); loaded = false; savedTo = null }
}
