package com.valoser.futacha.shared.media.analysis

import kotlinx.coroutines.flow.StateFlow

/** Why fetching the AI editors' runtime (11-8, the Play feature module) failed. */
enum class AiFeatureFailure {
    NETWORK, STORAGE, NOT_FROM_PLAY, OTHER,
    /** Play has installed it, but this running app cannot load it yet: closing and opening the app does. */
    RESTART_NEEDED
}

/** Where fetching the runtime is. [Missing] also covers a build that cannot fetch it. */
sealed interface AiFeatureInstallState {
    data object Missing : AiFeatureInstallState
    data object Pending : AiFeatureInstallState
    data class Downloading(val bytes: Long, val totalBytes: Long) : AiFeatureInstallState
    data object Installing : AiFeatureInstallState
    /** Play asks the person first (a large download on a metered network, for example). */
    data object NeedsConfirmation : AiFeatureInstallState
    data object Installed : AiFeatureInstallState
    data class Failed(val reason: AiFeatureFailure) : AiFeatureInstallState
}

/**
 * Fetches the runtime from Play when [CpuInferenceBackends.current] has none (the app's Play builds; the GitHub reference app
 * and debug builds carry it). The app registers it in [AiFeatureInstallers]; shared only asks.
 */
interface AiFeatureInstaller {
    val state: StateFlow<AiFeatureInstallState>
    /**
     * Counts every news of the fetch (one with the same values as before too) and every request. The screen's wait for
     * 再試行 starts again on each, as the installer's own does ([state] alone does not change on a repeated value).
     */
    val news: StateFlow<Long>
    /**
     * How long until [install] would make a new request while one is under way, on the installer's own clock; 0 when it
     * would now. The screen offers 再試行 from this, so the button and the installer never decide on different clocks.
     */
    fun millisUntilRequestAllowed(): Long
    /** Fetch it now (an AI entry was used, or "再試行"). Nothing when it is already there or being fetched. */
    fun install()
    /** Answer Play's question ([AiFeatureInstallState.NeedsConfirmation]) on the shown screen. */
    fun confirm()
    /**
     * After start, for a person with an AI editor turned on: let Play fetch it when convenient, and fetch it now on an
     * unmetered network when models are already installed (someone coming from a build that had it).
     */
    fun prefetch(modelsInstalled: Boolean)
}

object AiFeatureInstallers {
    @Volatile var current: AiFeatureInstaller? = null
}

internal const val AI_FEATURE_MISSING_MESSAGE = "AI の部品がまだありません"
internal const val AI_FEATURE_FETCHING_MESSAGE = "AI の部品を取り込んでいます。「自動編集用モデル」で進み具合を確かめ、終わったらもう一度お試しください"

/** The text for a [AiFeatureInstallState], or null when nothing needs saying. */
internal fun aiFeatureInstallText(state: AiFeatureInstallState): String? = when (state) {
    AiFeatureInstallState.Missing -> "AI の部品（約14MB）がまだありません。自動編集を使う前に取り込みます。"
    AiFeatureInstallState.Pending -> "AI の部品を取り込む準備をしています…"
    is AiFeatureInstallState.Downloading -> "AI の部品をダウンロードしています…"
    AiFeatureInstallState.Installing -> "AI の部品を組み込んでいます…"
    AiFeatureInstallState.NeedsConfirmation -> "AI の部品の取り込みに確認が必要です。"
    AiFeatureInstallState.Installed -> null
    is AiFeatureInstallState.Failed -> when (state.reason) {
        AiFeatureFailure.NETWORK -> "AI の部品を取り込めませんでした（通信できません）。"
        AiFeatureFailure.STORAGE -> "AI の部品を取り込めませんでした（空き容量が足りません）。"
        AiFeatureFailure.NOT_FROM_PLAY ->
            "AI の部品は Google Play から入れたアプリでだけ取り込めます。GitHub 版の 参考アプリ には最初から入っています。"
        AiFeatureFailure.OTHER -> "AI の部品を取り込めませんでした。"
        AiFeatureFailure.RESTART_NEEDED -> "AI の部品を取り込みました。アプリを一度閉じて開き直すと使えます。"
    }
}
