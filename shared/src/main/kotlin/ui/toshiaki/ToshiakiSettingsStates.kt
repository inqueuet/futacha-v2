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
    val transientNoticeState = mutableStateOf<String?>(null)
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
    /**
     * What the folder picker was opened for (legacy, save_settings, save_ng). The file picker has its own
     * ([restoreFileBackupKindState]): a file still being read when a save was started read the save's kind and was
     * restored as the wrong one. Each picker's kind changes only as that picker opens, and opening it again cancels its
     * earlier read.
     */
    val restoreBackupKindState = mutableStateOf("settings")

    /** What the file picker was opened for (settings, ng). */
    val restoreFileBackupKindState = mutableStateOf("settings")
    var restoreBackupKind by restoreBackupKindState
    val infoDialogState = mutableStateOf<String?>(null)
    var infoDialog by infoDialogState
    val cacheWarningOpenState = mutableStateOf(false)
    var cacheWarningOpen by cacheWarningOpenState
    val cacheEndpointDialogOpenState = mutableStateOf(false)
    var cacheEndpointDialogOpen by cacheEndpointDialogOpenState
    val cacheEndpointDraftState = mutableStateOf("")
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
