package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.inTurn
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
    /** The most icons kept: the board list holds far fewer, and a stored value has [MAX_COMPAT_PREFERENCE_VALUE_CHARS]. */
    internal const val MAX_ICONS = 300
    private val _icons = MutableStateFlow<Map<String, String>>(emptyMap())
    val icons: StateFlow<Map<String, String>> = _icons.asStateFlow()
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    /** Set only once the saved icons were read: nothing is saved over icons that could not be read. */
    @kotlin.concurrent.Volatile private var loaded = false
    /** The text last saved (or read): the same icons are not saved again. */
    private val lastSaved = java.util.concurrent.atomic.AtomicReference<String?>(null)
    /** The store the host loaded from; learned icons are saved there. */
    @kotlin.concurrent.Volatile private var savedTo: ClassicStore? = null
    // One read-change-write of the store at a time, on a queue: no lock is held over the disk (LockIoArchitectureTest).
    private val loadLock = com.valoser.futacha.shared.util.WorkQueue("aimoge-board-icons", maxRequests = 64)

    /**
     * [current] after reading the board list [boards]: each board in it takes its icon now (one with none, or an unsafe
     * one, is dropped) and becomes the newest. The oldest go first past [MAX_ICONS] or past the stored value's limit,
     * so the table always fits (re-audit: it kept every icon ever read, grew past the limit and could no longer be saved).
     */
    internal fun learned(current: Map<String, String>, boards: List<AimogeBoardInfo>): Map<String, String> {
        val next = LinkedHashMap(current)
        for (board in boards) {
            next.remove(board.url)
            board.iconUrl?.takeIf(::isSafeIcon)?.let { next[board.url] = it }
        }
        fun cost(key: String, value: String) =
            Json.encodeToString(String.serializer(), key).length + Json.encodeToString(String.serializer(), value).length + 2
        var length = 1 + next.entries.sumOf { cost(it.key, it.value) }
        while (next.isNotEmpty() && (next.size > MAX_ICONS || length > MAX_COMPAT_PREFERENCE_VALUE_CHARS)) {
            val oldest = next.entries.first()
            length -= cost(oldest.key, oldest.value)
            next.remove(oldest.key)
        }
        return next
    }

    /** The icons of [boards] learned (see [learned]); returns the value to save. */
    fun learn(boards: List<AimogeBoardInfo>): String = encode(_icons.updateAndGet { learned(it, boards) })

    private fun encode(icons: Map<String, String>): String = Json.encodeToString(serializer, icons)

    /**
     * Learns [boards] once and saves the icons when they differ from what was saved. The saved icons are read first,
     * and nothing is saved while they cannot be read. A save that fails is tried again at the next list. Saves are not
     * held under a lock: after a save, the icons are saved again when they moved on meanwhile, so the last save is the
     * newest icons whichever save ends last.
     */
    suspend fun learnAndSave(store: ClassicStore?, boards: List<AimogeBoardInfo>) {
        val target = store ?: savedTo
        if (target != null) load(target)
        learn(boards)
        if (target == null || !loaded) return
        repeat(SAVE_ROUNDS) {
            val text = encode(_icons.value)
            if (text == lastSaved.get()) return
            val saved = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                target.savePreference(PREFERENCE_KEY, text)
            }
            if (saved.isFailure) return
            lastSaved.set(text)
        }
    }

    /**
     * Reads the saved icons once per process. "Loaded" is set only after a read that went through: a failed or cancelled
     * read is read again, and until then nothing is saved (re-audit: a failed read counted as read, and the next save
     * wrote only the icons learned since over the saved ones).
     */
    suspend fun load(store: ClassicStore) {
        savedTo = store
        if (loaded) return
        loadLock.inTurn {
            if (loaded) return@inTurn
            val read = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { store.loadPreference(PREFERENCE_KEY) }
            if (read.isFailure) return@inTurn
            val text = read.getOrNull()
            val saved = text?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }
            if (saved != null) {
                _icons.update { mine -> learned(saved.filterValues(::isSafeIcon) + mine, emptyList()) }
                lastSaved.set(text)
            }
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

    internal fun resetForTest() { _icons.value = emptyMap(); loaded = false; savedTo = null; lastSaved.set(null) }

    private const val SAVE_ROUNDS = 3
}
