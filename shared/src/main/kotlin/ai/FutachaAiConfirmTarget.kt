package com.valoser.futacha.shared.ai

/**
 * What a confirmed command acts on, so the confirmation can carry it and the run after OK goes on only on the same one.
 * The screen can move while the question is open (the watch or a link opens a board or a thread, also with AI commands
 * off), and a command that took "what is open" at OK saved or drafted on whatever was open then, not what was asked.
 */
enum class AiConfirmTargetKind {
    /** One row it deletes: its key is the delete's own ([com.valoser.futacha.shared.ui.AiDeleteKey]). */
    DeleteOne,
    /** The thread it saves or drafts on. */
    Thread,
    /** The board it drafts on or changes. */
    Board,
    /** Everything of a kind, or a setting of the whole app: nothing on screen changes it. */
    Everything,
}

/**
 * The target kind of every action that can be confirmed ([requiresConfirmation]); null for the others. A new action
 * that can be confirmed must be given one (`FutachaAiConfirmTargetTest` goes over every action).
 */
fun FutachaAiAction.confirmTargetKind(): AiConfirmTargetKind? = when (this) {
    FutachaAiAction.DeleteHistoryEntry,
    FutachaAiAction.DeleteSavedThread,
    FutachaAiAction.DeleteBoard -> AiConfirmTargetKind.DeleteOne
    FutachaAiAction.SaveCurrentThread,
    FutachaAiAction.SaveThread,
    FutachaAiAction.DraftReply -> AiConfirmTargetKind.Thread
    FutachaAiAction.DraftThread,
    FutachaAiAction.SetCatalogMode,
    FutachaAiAction.AddWatchWord -> AiConfirmTargetKind.Board
    FutachaAiAction.ClearHistory,
    FutachaAiAction.ClearSavedThreads,
    FutachaAiAction.AddBoard,
    FutachaAiAction.EnablePrivacyFilter,
    FutachaAiAction.DisablePrivacyFilter,
    FutachaAiAction.EnableBackgroundRefresh,
    FutachaAiAction.DisableBackgroundRefresh,
    FutachaAiAction.EnableThreadSummaryMode,
    FutachaAiAction.DisableThreadSummaryMode,
    FutachaAiAction.EnableAiPostFilter,
    FutachaAiAction.DisableAiPostFilter,
    FutachaAiAction.AddNgWord,
    FutachaAiAction.AddNgHeader -> AiConfirmTargetKind.Everything
    else -> null
}

/** Whether [this] can ever ask first: by its risk, or as a settings change from an outside link. */
fun FutachaAiAction.canBeConfirmed(): Boolean =
    risk == FutachaAiCommandRisk.Confirm || changesPersistentSettings()
