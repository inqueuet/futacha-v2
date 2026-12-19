package com.valoser.futacha.shared.ui.toshiaki
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ArchiveReportOutboxStats
import com.valoser.futacha.shared.classic.ClassicImageCacheUsage
import com.valoser.futacha.shared.ui.image.CompatibilityCacheLocation

/** What the settings page shown reports: storage used, archive report counts, backup and version messages. A new one for each settings page, like the `remember(path)` states it replaced. */
internal class ToshiakiSettingsStorageState {
    val autoSaveUsageBytesState = mutableStateOf<Long?>(null)
    var autoSaveUsageBytes by autoSaveUsageBytesState
    val threadCacheUsageBytesState = mutableStateOf<Long?>(null)
    var threadCacheUsageBytes by threadCacheUsageBytesState
    val attachmentCacheUsageBytesState = mutableStateOf<Long?>(null)
    var attachmentCacheUsageBytes by attachmentCacheUsageBytesState
    val imageCacheUsageState = mutableStateOf<ClassicImageCacheUsage?>(null)
    var imageCacheUsage by imageCacheUsageState
    val cacheAvailableBytesState = mutableStateOf<Map<CompatibilityCacheLocation, Long?>>(emptyMap())
    var cacheAvailableBytes by cacheAvailableBytesState
    val archiveReportStatsState = mutableStateOf<ArchiveReportOutboxStats?>(null)
    var archiveReportStats by archiveReportStatsState
    val backupMessageState = mutableStateOf<String?>(null)
    var backupMessage by backupMessageState
    val referenceVersionMessageState = mutableStateOf<String?>(null)
    var referenceVersionMessage by referenceVersionMessageState
    val transientNoticeState = com.valoser.futacha.shared.ui.TimedShowState<String>()
    var transientNotice by transientNoticeState
}

/** The dialogs and confirmations open on the settings page shown, and what they edit. A new one for each settings page, like the `remember(path)` states it replaced. */
internal class ToshiakiSettingsDialogState {
    val appStateDialogState = mutableStateOf<ToshiakiAppStateSetting?>(null)
    var appStateDialog by appStateDialogState
    val ascii2dEndpointDialogState = mutableStateOf(false)
    var ascii2dEndpointDialog by ascii2dEndpointDialogState
    val editingEntryState = mutableStateOf<ToshiakiSettingEntry?>(null)
    var editingEntry by editingEntryState
    val directoryMenuEntryState = mutableStateOf<ToshiakiSettingEntry?>(null)
    var directoryMenuEntry by directoryMenuEntryState
    val backgroundAlwaysNoticeState = mutableStateOf<ToshiakiSettingEntry?>(null)
    var backgroundAlwaysNotice by backgroundAlwaysNoticeState
    val confirmThreadCacheClearState = mutableStateOf(false)
    var confirmThreadCacheClear by confirmThreadCacheClearState
    val confirmImageCacheClearState = mutableStateOf(false)
    var confirmImageCacheClear by confirmImageCacheClearState
    val confirmAttachmentClearState = mutableStateOf(false)
    var confirmAttachmentClear by confirmAttachmentClearState
    val confirmArchiveReportClearState = mutableStateOf(false)
    var confirmArchiveReportClear by confirmArchiveReportClearState
    val archiveReportInfoOpenState = mutableStateOf(false)
    var archiveReportInfoOpen by archiveReportInfoOpenState
    val infoDialogState = mutableStateOf<String?>(null)
    var infoDialog by infoDialogState
    val cacheWarningOpenState = mutableStateOf(false)
    var cacheWarningOpen by cacheWarningOpenState
    val cacheEndpointDialogOpenState = mutableStateOf(false)
    var cacheEndpointDialogOpen by cacheEndpointDialogOpenState
    val cacheEndpointDraftState = mutableStateOf("")
    /** Why the draft address was refused, shown under the field (not behind the dialog). */
    val cacheEndpointErrorState = mutableStateOf<String?>(null)
    var cacheEndpointDraft by cacheEndpointDraftState
    val customFontDialogOpenState = mutableStateOf(false)
    var customFontDialogOpen by customFontDialogOpenState
    val ptmtDialogOpenState = mutableStateOf(false)
    var ptmtDialogOpen by ptmtDialogOpenState
    val cookieReacquireConfirmState = mutableStateOf(false)
    var cookieReacquireConfirm by cookieReacquireConfirmState
    val ptmtValueState = mutableStateOf("")
    var ptmtValue by ptmtValueState
    val ptmtCheckState = mutableStateOf("")
    var ptmtCheck by ptmtCheckState
    val ptmtMessageState = mutableStateOf<String?>(null)
    var ptmtMessage by ptmtMessageState
    val ptmtConfiguredState = mutableStateOf(false)
    var ptmtConfigured by ptmtConfiguredState
}

/**
 * What the backup folder picker was opened for. It is given to the picker as it opens and comes back with the folder
 * ([com.valoser.futacha.shared.ui.board.rememberPurposeDirectoryPickerLauncher]), saved with the wait: a screen made
 * again while the picker shows keeps it. Before, it was screen state that a remade screen set back to "settings", and
 * the folder chosen for a save was restored from instead. [wire] is also the kind the messages and dates are told by.
 */
internal enum class ToshiakiFolderBackupPurpose(
    val wire: String,
    /** The old app's backup is only read; a save is only written. Neither keeps the folder. */
    val use: com.valoser.futacha.shared.ui.board.FolderUse,
) {
    LEGACY("legacy", com.valoser.futacha.shared.ui.board.FolderUse.READ_ONCE),
    SAVE_SETTINGS("save_settings", com.valoser.futacha.shared.ui.board.FolderUse.WRITE_ONCE),
    SAVE_NG("save_ng", com.valoser.futacha.shared.ui.board.FolderUse.WRITE_ONCE);

    companion object {
        /** The purpose a pick came back with; null (nothing is done) for any other text. */
        fun of(saved: String?): ToshiakiFolderBackupPurpose? = entries.firstOrNull { it.wire == saved }
    }
}

/** What the backup file picker was opened for, as [ToshiakiFolderBackupPurpose]. */
internal enum class ToshiakiFileBackupPurpose(val wire: String) {
    SETTINGS("settings"), NG("ng");

    companion object {
        fun of(saved: String?): ToshiakiFileBackupPurpose? = entries.firstOrNull { it.wire == saved }
    }
}
