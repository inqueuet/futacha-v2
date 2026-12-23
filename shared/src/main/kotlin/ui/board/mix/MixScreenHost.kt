package com.valoser.futacha.shared.ui.board.mix

import androidx.compose.runtime.*
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mix.*
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.httpClient
import com.valoser.futacha.shared.ui.board.stateStore
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val LocalHasExistingMix = staticCompositionLocalOf { false }

/** Existing definitions stay accessible even after their boards have been removed. */
internal fun mixOfferable(boardUrls: List<String>, definitions: String? = null): Boolean =
    mixDefinitionsOnRead(definitions).isNotEmpty() || boardUrls.count { !it.contains("example.com") } >= 2

internal fun mixDefinitionsOnRead(raw: String?): List<MixDefinition> = when (val loaded = decodeMixDefinitions(raw)) {
    is MixLoadResult.Ok -> loaded.mixes
    is MixLoadResult.ReadOnly -> loaded.mixes
}

/** The last saved list read and what it decoded to: a list unchanged since is not decoded again. */
internal class MixDefinitionsDecoded(private val decode: (String?) -> List<MixDefinition>) {
    private var read: String? = null
    private var mixes: List<MixDefinition>? = null

    suspend fun of(raw: String?): List<MixDefinition> {
        mixes?.takeIf { raw == read }?.let { return it }
        val decoded = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { decode(raw) }
        read = raw
        mixes = decoded
        return decoded
    }
}

private data class MixListRead(val loaded: Boolean, val raw: String?)

/**
 * The saved MIX list, null until the store has loaded. Only its own key is followed, it is decoded on the parsing
 * threads, and only while the screen is shown (started). Before, every settings change decoded it again on the main
 * thread, also while the screen was stopped. A list unchanged since the last decode is not decoded again when the
 * screen comes back; the list shown stays as it was while the screen is stopped.
 */
@Composable
internal fun rememberMixDefinitionsWhileShown(store: ClassicStore): List<MixDefinition>? =
    rememberMixDefinitionsWhileShown(store.isLoaded, store.preferences)

@Composable
internal fun rememberMixDefinitionsWhileShown(
    isLoaded: kotlinx.coroutines.flow.Flow<Boolean>,
    preferences: kotlinx.coroutines.flow.Flow<Map<String, String>>,
    decode: (String?) -> List<MixDefinition> = ::mixDefinitionsOnRead,
): List<MixDefinition>? {
    val shown by com.valoser.futacha.shared.ui.rememberScreenShown()
    // Keyed on the decoding too (a reference to the same function is equal each composition): a new one decodes anew.
    val decoded = remember(isLoaded, preferences, decode) { MixDefinitionsDecoded(decode) }
    val definitions by produceState<List<MixDefinition>?>(null, isLoaded, preferences, shown, decoded) {
        if (!shown) return@produceState
        @Suppress("CollectWhileStopped") // runs only while shown: it returns above when not
        kotlinx.coroutines.flow.combine(isLoaded, preferences.map { it[MIX_DEFINITIONS_KEY] }) { loaded, raw -> MixListRead(loaded, raw) }
            .distinctUntilChanged()
            .collectLatest { read -> value = if (read.loaded) decoded.of(read.raw) else null }
    }
    return definitions
}

internal sealed interface MixOpenResult {
    data class Opened(val id: String) : MixOpenResult
    data object Cancelled : MixOpenResult
    data class Refused(val message: String) : MixOpenResult

    fun idOrReport(report: (String) -> Unit): String? = when (this) {
        is Opened -> id
        Cancelled -> null
        is Refused -> { report(message); null }
    }
}

/** Opens the first MIX, or makes it. A double tap makes one: the later tap opens what the earlier one made ([MixStore.createOnce]). */
internal suspend fun firstMixIdOrCreate(
    store: ClassicStore, boardUrls: List<String>, nowMillis: Long, confirmMembers: suspend (List<String>) -> Boolean,
): MixOpenResult {
    val mixStore = MixStore(store)
    val loaded = mixStore.load()
    val mixes = when (loaded) {
        is MixLoadResult.Ok -> loaded.mixes
        is MixLoadResult.ReadOnly -> loaded.mixes
    }
    mixes.firstOrNull()?.let { return MixOpenResult.Opened(it.id) }
    if (loaded is MixLoadResult.ReadOnly) return MixOpenResult.Refused("まとめカタログを読み込めません：${loaded.reason}")
    val members = boardUrls.filter { !it.contains("example.com") }.take(MAX_MIX_MEMBERS)
    if (members.size < 2) return MixOpenResult.Refused("板を2つ以上登録してください")
    if (!confirmMembers(members)) return MixOpenResult.Cancelled
    return when (val created = mixStore.createOnce("まとめ", members, MixOrderKind.ALTERNATE, nowMillis)) {
        is MixCreateResult.Refused -> MixOpenResult.Refused(created.message)
        is MixCreateResult.Created -> MixOpenResult.Opened(created.id)
    }
}

/** The MIX screen for a mode that keeps its own navigation: reads the definition, resolves it, leaves when it is gone. */
@Composable
internal fun MixScreenHost(
    mixId: String,
    store: ClassicStore,
    repository: BoardRepository,
    boards: List<BoardSummary>,
    onExit: () -> Unit,
    onOpen: (MixEntry) -> Unit,
    onSwitch: (String) -> Unit,
    stateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = null,
    /** Gives each row its board's watch words; null leaves them empty. */
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp? = null,
    projectEntries: suspend (List<MixEntry>) -> List<MixEntry> = { it },
    catalogWordNgEnabled: Boolean = true,
    modePolicy: MixModePolicy = MixModePolicy.FUTACHA,
    gridColumns: MixGridColumns = MixGridColumns.DEFAULT,
    onUnavailable: (String) -> Unit = {}
) {
    if (!com.valoser.futacha.shared.site.MixAvailability.enabled) {
        LaunchedEffect(mixId) { onExit() }
        return
    }
    val definitions = rememberMixDefinitionsWhileShown(store)
    val definition = definitions?.firstOrNull { it.id == mixId }
    if (definitions != null && definition == null) {
        LaunchedEffect(mixId) { onExit(); onUnavailable("まとめカタログが見つからないため、閉じました") }
        return
    }
    if (definition == null) return
    val resolved = remember(definition, boards) {
        resolveMixMembers(definition, boards, AimogeAvailability.sitesEnabled, { com.valoser.futacha.shared.repo.SiteRefreshPause.sitePausedNow() },
            { url -> com.valoser.futacha.shared.repo.SiteRefreshPause.boardPausedNow(com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(url) ?: url) })
    }
    androidx.activity.compose.BackHandler(onBack = onExit)
    stateHolder.SaveableStateProvider(mixId) {
        FutachaMixScreen(
            mix = resolved, repository = repository, store = store, onBack = onExit, onOpen = onOpen,
            registeredBoards = boards, onSwitch = onSwitch, stateStore = stateStore,
            httpClient = httpClient, fileSystem = fileSystem, projectEntries = projectEntries, catalogWordNgEnabled = catalogWordNgEnabled, modePolicy = modePolicy,
            gridColumns = gridColumns
        )
    }
}
