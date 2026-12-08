package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.HISTORY_ARCHIVE_VERSION
import com.valoser.futacha.shared.model.HistoryArchiveManifest
import com.valoser.futacha.shared.model.HistoryArchivePayloadStatus
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.HISTORY_ARCHIVE_DIRECTORY
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.MAX_HISTORY_ARCHIVE_ENTRIES
import com.valoser.futacha.shared.repository.MAX_HISTORY_ARCHIVE_FILES_PER_ENTRY
import com.valoser.futacha.shared.repository.MAX_HISTORY_ARCHIVE_MANIFEST_BYTES
import com.valoser.futacha.shared.repository.MAX_HISTORY_ARCHIVE_TOTAL_FILES
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.safeHistoryArchiveExportSizeAdd
import com.valoser.futacha.shared.repository.readHistoryArchiveBytes
import com.valoser.futacha.shared.state.AppHistoryArchiveImportResult
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.exportAppHistoryArchive
import com.valoser.futacha.shared.state.importAppHistoryArchive
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * Where futacha's history export reads saved bodies and media from. C-1: the imported threads (imported_threads)
 * too: without them an imported thread went into the new archive as history only, and 「書き出してから削除」 then
 * purged the imported repository, losing its body and images.
 */
internal fun futachaHistoryArchiveSources(
    autoSaved: SavedThreadRepository?,
    activeSaved: SavedThreadRepository?,
    imported: SavedThreadRepository?
): List<SavedThreadRepository> = listOfNotNull(autoSaved, activeSaved, imported).distinct()

private const val MAX_HISTORY_ARCHIVE_PREVIEW_CANDIDATES = 500
private const val MAX_HISTORY_ARCHIVE_SCANNED_NAMES = 10_000

data class FutachaHistoryArchivePreview(
    val archiveDirectory: String,
    val archiveId: String,
    val exportedAtEpochMillis: Long,
    val entries: List<FutachaHistoryArchivePreviewEntry>
)

data class FutachaHistoryArchivePreviewEntry(
    val snapshotId: String,
    val historyEntry: ThreadHistoryEntry,
    val payloadStatus: HistoryArchivePayloadStatus,
    val payloadBytes: Long,
    val alreadyExistsInHistory: Boolean
)

internal fun buildFutachaHistoryArchiveId(epochMillis: Long): String {
    return "history_$epochMillis"
}

internal fun buildFutachaHistoryArchiveUnavailableMessage(): String {
    return "履歴アーカイブを利用できません"
}

internal fun buildFutachaHistoryArchiveMissingMessage(): String {
    return "インポートできる履歴アーカイブがありません"
}

internal fun buildFutachaHistoryArchiveExportMessage(
    entryCount: Int,
    archiveDirectory: String,
    omittedEntryCount: Int = 0,
    /** C-6: saved files the archive could not take (futacha only passes it; 0 keeps the other modes' text). */
    failedCopyCount: Int = 0
): String {
    val base = "履歴アーカイブを作成しました: ${entryCount}件 ($archiveDirectory)"
    val withOmitted = if (omittedEntryCount > 0) {
        "$base。件数・容量の上限により${omittedEntryCount}件が含まれていません"
    } else {
        base
    }
    return if (failedCopyCount > 0) "$withOmitted。保存済みのファイル${failedCopyCount}件を書き出せませんでした" else withOmitted
}

internal fun buildFutachaHistoryArchiveExportThenClearMessage(entryCount: Int, archiveDirectory: String): String {
    return "履歴アーカイブを作成し、履歴を一括削除しました: ${entryCount}件 ($archiveDirectory)"
}

internal fun buildFutachaHistoryArchiveExportKeptHistoryMessage(
    entryCount: Int,
    archiveDirectory: String,
    omittedEntryCount: Int
): String {
    return "履歴アーカイブを作成しました: ${entryCount}件 ($archiveDirectory)。" +
        "件数・容量の上限により${omittedEntryCount}件が含まれないため、履歴は削除していません"
}

internal fun buildFutachaHistoryArchiveExportCopyFailedKeptHistoryMessage(
    entryCount: Int,
    archiveDirectory: String,
    failedCopyCount: Int
): String {
    return "履歴アーカイブを作成しました: ${entryCount}件 ($archiveDirectory)。" +
        "保存済みのファイル${failedCopyCount}件を書き出せなかったため、履歴は削除していません"
}

internal fun buildFutachaHistoryArchiveExportOtherCopiesKeptHistoryMessage(
    entryCount: Int,
    archiveDirectory: String,
    otherSavedCopyCount: Int
): String {
    return "履歴アーカイブを作成しました: ${entryCount}件 ($archiveDirectory)。" +
        "${otherSavedCopyCount}件のスレは別の場所にも保存されていて、そちらはアーカイブに入っていないため、履歴は削除していません"
}

internal fun buildFutachaHistoryArchiveExportChangedKeptHistoryMessage(
    entryCount: Int,
    archiveDirectory: String
): String {
    return "履歴アーカイブを作成しました: ${entryCount}件 ($archiveDirectory)。" +
        "書き出し中に履歴が追加・更新されたため、履歴は削除していません"
}

internal fun buildFutachaHistoryArchiveImportMessage(result: AppHistoryArchiveImportResult): String {
    val importedCount = result.archiveImport.importedHistoryEntries.size
    val merge = result.merge
    val base = "履歴アーカイブを読み込みました: ${importedCount}件、追加${merge.addedCount}件、更新${merge.updatedCount}件"
    // Shown only in the case that used to replace a complete copy (external review 12-07); otherwise unchanged.
    val kept = result.archiveImport.keptCompleteCount
    val withKept = if (kept > 0) "$base。画像などが欠けている${kept}件は、すでに保存されている完全な方をそのまま残しました" else base
    // Audit 2026-12-08 G07: shown only when some saved data could not be taken in (it was counted as history-only).
    val damaged = result.archiveImport.damagedPayloadCount
    return if (damaged > 0) "$withKept。保存データが壊れているか書き込めなかった${damaged}件は、履歴だけ読み込みました" else withKept
}

internal suspend fun exportAllFutachaHistoryArchive(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    sourceRepositories: List<SavedThreadRepository>,
    appVersion: String?,
    /** C-6: say how many saved files could not be written (futacha); off keeps compat/futaber's text. */
    reportFailedCopies: Boolean = false
): String {
    val fs = fileSystem ?: return buildFutachaHistoryArchiveUnavailableMessage()
    val now = Clock.System.now().toEpochMilliseconds()
    val result = exportAppHistoryArchive(
        stateStore = stateStore,
        fileSystem = fs,
        sourceRepositories = sourceRepositories,
        archiveId = buildFutachaHistoryArchiveId(now),
        exportedAtEpochMillis = now,
        appVersion = appVersion
    ).getOrThrow()
    return buildFutachaHistoryArchiveExportMessage(
        entryCount = result.manifest.entryCount,
        archiveDirectory = result.archiveDirectory,
        omittedEntryCount = result.omittedEntryCount,
        failedCopyCount = if (reportFailedCopies) result.failedCopyCount else 0
    )
}

internal suspend fun exportAllFutachaHistoryArchiveThenClear(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    sourceRepositories: List<SavedThreadRepository>,
    appVersion: String?,
    clearHistory: suspend (HistoryArchiveManifest) -> Boolean
): String {
    val fs = fileSystem ?: return buildFutachaHistoryArchiveUnavailableMessage()
    val now = Clock.System.now().toEpochMilliseconds()
    val result = exportAppHistoryArchive(
        stateStore = stateStore,
        fileSystem = fs,
        sourceRepositories = sourceRepositories,
        archiveId = buildFutachaHistoryArchiveId(now),
        exportedAtEpochMillis = now,
        appVersion = appVersion
    ).getOrThrow()
    if (result.omittedEntryCount > 0) {
        // Clearing now would lose the entries the archive could not hold.
        return buildFutachaHistoryArchiveExportKeptHistoryMessage(
            entryCount = result.manifest.entryCount,
            archiveDirectory = result.archiveDirectory,
            omittedEntryCount = result.omittedEntryCount
        )
    }
    if (result.failedCopyCount > 0) {
        // Clearing deletes the saved bodies and media; the archive lacks some of them.
        return buildFutachaHistoryArchiveExportCopyFailedKeptHistoryMessage(
            entryCount = result.manifest.entryCount,
            archiveDirectory = result.archiveDirectory,
            failedCopyCount = result.failedCopyCount
        )
    }
    if (result.otherSavedCopyCount > 0) {
        // The clear purges every saved copy of a thread; the archive holds only one of them.
        return buildFutachaHistoryArchiveExportOtherCopiesKeptHistoryMessage(
            entryCount = result.manifest.entryCount,
            archiveDirectory = result.archiveDirectory,
            otherSavedCopyCount = result.otherSavedCopyCount
        )
    }
    // Clearing removes the whole history; entries added or revisited while the archive
    // was written are not in it and would be lost.
    if (!clearHistory(result.manifest)) {
        return buildFutachaHistoryArchiveExportChangedKeptHistoryMessage(
            entryCount = result.manifest.entryCount,
            archiveDirectory = result.archiveDirectory
        )
    }
    return buildFutachaHistoryArchiveExportThenClearMessage(
        entryCount = result.manifest.entryCount,
        archiveDirectory = result.archiveDirectory
    )
}

internal suspend fun exportSelectedFutachaHistoryArchive(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    sourceRepositories: List<SavedThreadRepository>,
    appVersion: String?,
    selectedEntries: List<ThreadHistoryEntry>,
    /** C-6: as [exportAllFutachaHistoryArchive]'s. */
    reportFailedCopies: Boolean = false
): String {
    val fs = fileSystem ?: return buildFutachaHistoryArchiveUnavailableMessage()
    if (selectedEntries.isEmpty()) {
        return "エクスポートする履歴を選択してください"
    }
    val now = Clock.System.now().toEpochMilliseconds()
    val result = exportAppHistoryArchive(
        stateStore = stateStore,
        fileSystem = fs,
        sourceRepositories = sourceRepositories,
        archiveId = buildFutachaHistoryArchiveId(now),
        exportedAtEpochMillis = now,
        appVersion = appVersion,
        selectedEntries = selectedEntries
    ).getOrThrow()
    return buildFutachaHistoryArchiveExportMessage(
        entryCount = result.manifest.entryCount,
        archiveDirectory = result.archiveDirectory,
        omittedEntryCount = result.omittedEntryCount,
        failedCopyCount = if (reportFailedCopies) result.failedCopyCount else 0
    )
}

/**
 * External review 12-07: the archive the selection dialog showed. The selected import read the archive picked again at
 * that moment, which is another one when the history changed meanwhile (the snapshots chosen were then not found, or
 * came from another archive). The dialog's load records it here and the selected import reads that one.
 */
class FutachaHistoryImportPick {
    @Volatile
    var previewedArchiveDirectory: String? = null
}

/** [loadLatestFutachaHistoryArchivePreview], remembering the archive shown in [pick]. */
internal suspend fun loadLatestFutachaHistoryArchivePreview(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    pick: FutachaHistoryImportPick
): FutachaHistoryArchivePreview? = loadLatestFutachaHistoryArchivePreview(stateStore, fileSystem).also {
    pick.previewedArchiveDirectory = it?.archiveDirectory
}

internal suspend fun importLatestFutachaHistoryArchive(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    destinationRepository: SavedThreadRepository?,
    selectedSnapshotIds: Set<String>? = null,
    /** The archive the selection was made from ([FutachaHistoryImportPick]); null picks one as 全件 does. */
    archiveDirectory: String? = null
): String {
    val fs = fileSystem ?: return buildFutachaHistoryArchiveUnavailableMessage()
    val destination = destinationRepository ?: return buildFutachaHistoryArchiveUnavailableMessage()
    val archiveDirectory = if (archiveDirectory != null) {
        // Gone since the dialog showed it: another archive would not hold the snapshots chosen.
        archiveDirectory.takeIf { fs.exists("$it/manifest.json") }
    } else {
        findNextFutachaHistoryArchiveDirectory(stateStore, fs)
    } ?: return buildFutachaHistoryArchiveMissingMessage()
    val result = importAppHistoryArchive(
        stateStore = stateStore,
        fileSystem = fs,
        destinationRepository = destination,
        archiveDirectory = archiveDirectory,
        selectedSnapshotIds = selectedSnapshotIds
    ).getOrThrow()
    return buildFutachaHistoryArchiveImportMessage(result)
}

internal suspend fun findLatestFutachaHistoryArchiveDirectory(
    fileSystem: FileSystem,
    json: Json = Json { ignoreUnknownKeys = true }
): String? = withContext(AppDispatchers.io) {
    boundedHistoryArchiveCandidateNames(fileSystem)
        .mapNotNull { fileName ->
            val archiveName = fileName.trim().trim('/')
            if (archiveName.isBlank()) {
                return@mapNotNull null
            }
            val archiveDirectory = "$HISTORY_ARCHIVE_DIRECTORY/$archiveName"
            val manifest = loadBoundedHistoryArchiveManifest(fileSystem, archiveDirectory, json)
                ?: return@mapNotNull null
            archiveDirectory to manifest.exportedAtEpochMillis
        }
        .maxByOrNull { it.second }
        ?.first
}

internal suspend fun loadLatestFutachaHistoryArchivePreview(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    json: Json = Json { ignoreUnknownKeys = true }
): FutachaHistoryArchivePreview? {
    val fs = fileSystem ?: return null
    // Up to 500 manifests are validated and compared against 20,000 history
    // entries; callers launch from the UI scope.
    return withContext(AppDispatchers.io) { loadFutachaHistoryArchivePreview(stateStore, fs, json) }
}

private suspend fun loadFutachaHistoryArchivePreview(
    stateStore: AppStateStore,
    fs: FileSystem,
    json: Json
): FutachaHistoryArchivePreview? {
    val archiveDirectory = findNextFutachaHistoryArchiveDirectory(stateStore, fs, json) ?: return null
    val manifest = loadBoundedHistoryArchiveManifest(fs, archiveDirectory, json) ?: return null
    val currentKeys = stateStore.historyValueKeys()
    return FutachaHistoryArchivePreview(
        archiveDirectory = archiveDirectory,
        archiveId = manifest.archiveId,
        exportedAtEpochMillis = manifest.exportedAtEpochMillis,
        entries = manifest.entries.map { entry ->
            FutachaHistoryArchivePreviewEntry(
                snapshotId = entry.snapshotId,
                historyEntry = entry.historyEntry,
                payloadStatus = entry.payloadStatus,
                payloadBytes = entry.payloadFiles.fold(0L) { total, file ->
                    safeHistoryArchiveExportSizeAdd(total, file.sizeBytes)
                },
                alreadyExistsInHistory = buildHistoryIdentityKey(entry.historyEntry) in currentKeys
            )
        }
    )
}

internal suspend fun findNextFutachaHistoryArchiveDirectory(
    stateStore: AppStateStore,
    fileSystem: FileSystem,
    json: Json = Json { ignoreUnknownKeys = true }
): String? = withContext(AppDispatchers.io) {
    val currentKeys = stateStore.historyValueKeys()
    // One manifest at a time: each is scored and dropped before the next is read (re-audit M35: all of them, up to 500
    // of up to 4 MB, were held in memory together just to pick one).
    var best: Triple<String, Int, Long>? = null
    forEachFutachaHistoryArchiveManifest(fileSystem, json) { directory, manifest ->
        val newEntries = manifest.entries.count { entry -> buildHistoryIdentityKey(entry.historyEntry) !in currentKeys }
        val candidate = Triple(directory, newEntries, manifest.exportedAtEpochMillis)
        val current = best
        if (current == null || newEntries > current.second ||
            (newEntries == current.second && manifest.exportedAtEpochMillis > current.third)
        ) {
            best = candidate
        }
    }
    best?.first
}

internal fun buildImportedHistoryRepository(fileSystem: FileSystem?): SavedThreadRepository? {
    return fileSystem?.let { fs ->
        StoreFactory.savedThreadRepository(fs, baseDirectory = IMPORTED_HISTORY_DIRECTORY)
    }
}

private suspend fun AppStateStore.historyValueKeys(): Set<String> {
    return historyValue().mapTo(linkedSetOf(), ::buildHistoryIdentityKey)
}

private suspend fun forEachFutachaHistoryArchiveManifest(
    fileSystem: FileSystem,
    json: Json,
    onManifest: (directory: String, manifest: HistoryArchiveManifest) -> Unit
) {
    boundedHistoryArchiveCandidateNames(fileSystem).forEach { fileName ->
        val archiveName = fileName.trim().trim('/')
        if (archiveName.isBlank()) return@forEach
        val archiveDirectory = "$HISTORY_ARCHIVE_DIRECTORY/$archiveName"
        val manifest = loadBoundedHistoryArchiveManifest(fileSystem, archiveDirectory, json) ?: return@forEach
        onManifest(archiveDirectory, manifest)
    }
}

private suspend fun boundedHistoryArchiveCandidateNames(fileSystem: FileSystem): List<String> {
    return fileSystem.listFiles(HISTORY_ARCHIVE_DIRECTORY)
        .asSequence()
        .take(MAX_HISTORY_ARCHIVE_SCANNED_NAMES)
        .map { it.trim().trim('/') }
        .filter { it.isNotBlank() }
        .sortedDescending()
        .take(MAX_HISTORY_ARCHIVE_PREVIEW_CANDIDATES)
        .toList()
}

private suspend fun loadBoundedHistoryArchiveManifest(
    fileSystem: FileSystem,
    archiveDirectory: String,
    json: Json
): HistoryArchiveManifest? {
    val path = "$archiveDirectory/manifest.json"
    val size = runSuspendCatchingPreservingCancellation { fileSystem.getFileSize(path) }.getOrNull()
        ?: return null
    if (size !in 0L..MAX_HISTORY_ARCHIVE_MANIFEST_BYTES) return null
    val payload = fileSystem.readHistoryArchiveBytes(path, MAX_HISTORY_ARCHIVE_MANIFEST_BYTES).getOrNull()
        ?.decodeToString() ?: return null
    val manifest = withContext(AppDispatchers.parsing) {
        runCatching {
            json.decodeFromString(HistoryArchiveManifest.serializer(), payload)
        }.getOrNull()
    } ?: return null
    // External review 12-07: an archive the import refuses (a newer app's format) was still offered and picked over
    // a readable one, and the import then failed.
    if (manifest.archiveVersion !in 1..HISTORY_ARCHIVE_VERSION) return null
    if (manifest.entries.size > MAX_HISTORY_ARCHIVE_ENTRIES) return null
    if (manifest.entryCount != manifest.entries.size) return null
    if (manifest.entries.mapTo(hashSetOf()) { it.snapshotId }.size != manifest.entries.size) return null
    if (manifest.entries.sumOf { entry -> entry.payloadFiles.size.toLong() } > MAX_HISTORY_ARCHIVE_TOTAL_FILES) {
        return null
    }
    if (manifest.entries.any { entry ->
            entry.payloadFiles.size > MAX_HISTORY_ARCHIVE_FILES_PER_ENTRY ||
                entry.payloadFiles.mapTo(hashSetOf()) { it.relativePath }.size != entry.payloadFiles.size ||
                runCatching {
                    entry.payloadFiles.fold(0L) { total, file ->
                        safeHistoryArchiveExportSizeAdd(total, file.sizeBytes)
                    }
                }.isFailure
        }
    ) return null
    return manifest
}

private suspend fun AppStateStore.historyValue(): List<ThreadHistoryEntry> {
    return readHistory()
}

/** Whether the archive contains the current revisions of all history rows. */
internal fun isHistoryCoveredByArchive(
    currentHistory: List<ThreadHistoryEntry>,
    manifest: HistoryArchiveManifest
): Boolean {
    val archived = manifest.entries.associate { entry ->
        buildHistoryIdentityKey(entry.historyEntry) to entry.historyEntry
    }
    return currentHistory.all { entry ->
        archived[buildHistoryIdentityKey(entry)]?.copy(hasSelfPost = entry.hasSelfPost) == entry
    }
}

private fun buildHistoryIdentityKey(entry: ThreadHistoryEntry): String {
    val boardKey = entry.boardId.ifBlank { entry.boardUrl }
    return "${boardKey.trim()}|${entry.threadId.trim()}"
}
