package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.readTextWithin
import com.valoser.futacha.shared.util.readBytesWithin
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.valoser.futacha.shared.util.LocalNewFile
import com.valoser.futacha.shared.util.Logger
import java.io.File

private const val RECOVERY_LOG_TAG = "PreferencesRecovery"
private const val CORRUPT_BACKUP_INFIX = ".corrupt-"
private const val RECOVERY_NOTICE_SUFFIX = ".recovery-notice.txt"
private const val MAX_CORRUPT_BACKUPS = 3
private const val MAX_RECOVERY_INPUT_BYTES = 64L * 1024 * 1024

/**
 * Replaces a damaged settings file with every entry that can still be decoded
 * instead of empty preferences, keeps a copy of the damaged file, and leaves a
 * notice for the user (in particular when the app-lock password was lost).
 * [settingsFile] returns null when the file location is not known yet.
 */
internal fun recoveringPreferencesCorruptionHandler(
    settingsFile: () -> File?,
    nowMillis: () -> Long = System::currentTimeMillis
): ReplaceFileCorruptionHandler<Preferences> = ReplaceFileCorruptionHandler { error ->
    recoverCorruptPreferencesFile(settingsFile(), error, nowMillis())
}

/**
 * The lock is left off only when the damaged bytes were read and show none: a file that could not be read, or is over
 * [maxBytes], may have held one, so the marker is set (the app opened with no lock, and nothing said so).
 */
internal fun recoverCorruptPreferencesFile(
    file: File?,
    error: CorruptionException,
    nowMillis: Long,
    maxBytes: Long = MAX_RECOVERY_INPUT_BYTES,
): Preferences {
    val bytes = file?.takeIf { it.isFile }?.let { damaged ->
        runCatching { damaged.readBytesWithin(maxBytes) }
            .onFailure { failure -> Logger.e(RECOVERY_LOG_TAG, "Could not read the damaged settings file", failure) }.getOrNull()
    }
    val backup = file?.let { runCatching { backUpCorruptFile(it, nowMillis, maxBytes) }.onFailure { failure ->
        Logger.e(RECOVERY_LOG_TAG, "Could not keep a copy of the damaged settings file", failure)
    }.getOrNull() }
    val recovery = bytes?.let(::recoverDamagedPreferences) ?: unreadDamagedPreferences()
    val preferences = mutablePreferencesOf()
    recovery.values.forEach { (key, value) -> preferences.putRecovered(key, value) }
    Logger.e(
        RECOVERY_LOG_TAG,
        "Settings file was damaged; recovered ${recovery.values.size} entries" +
            if (recovery.appLockPasswordLost) " (app-lock password lost)" else "",
        error
    )
    if (file != null) {
        val message = buildSettingsRecoveryNoticeMessage(
            recoveredEntryCount = if (bytes == null) 0 else recovery.values.size,
            appLockPasswordLost = recovery.appLockPasswordLost,
            backupFileName = backup?.name
        )
        val noticeFile = recoveryNoticeFile(file)
        runCatching { noticeFile.writeText(message) }.onFailure { failure ->
            Logger.e(RECOVERY_LOG_TAG, "Could not persist the settings recovery notice", failure)
        }
        SettingsRecoveryNotices.post(message) { noticeFile.delete() }
    }
    return preferences
}

/** Re-posts a recovery notice that was not acknowledged before the process ended. */
internal fun restorePendingSettingsRecoveryNotice(settingsFile: File) {
    val noticeFile = recoveryNoticeFile(settingsFile)
    if (!noticeFile.isFile) return
    val message = runCatching { noticeFile.readTextWithin(com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES) }.getOrNull()?.takeIf(String::isNotBlank) ?: run {
        noticeFile.delete()
        return
    }
    SettingsRecoveryNotices.post(message) { noticeFile.delete() }
}

private fun recoveryNoticeFile(settingsFile: File) = File(settingsFile.path + RECOVERY_NOTICE_SUFFIX)

/**
 * Phase 14 stage 3 (12-B2): a file over [MAX_RECOVERY_INPUT_BYTES] is neither read nor copied (it was copied whole),
 * but moved aside whole (a rename needs no room);
 * the oldest copies go before the new one is written, so a nearly full disk has their room; a copy that fails half
 * way is removed.
 */
internal fun backUpCorruptFile(
    file: File,
    nowMillis: Long,
    maxBytes: Long = MAX_RECOVERY_INPUT_BYTES,
    copy: (from: File, to: File) -> Unit = { from, to -> from.copyTo(to) },
): File? {
    if (!file.isFile) return null
    // A clock set back, or two damages in one millisecond, give the name of an earlier copy: it keeps its own.
    val folder = file.absoluteFile.parentFile
    val backup = File(folder, LocalNewFile.freePrefix(folder, "${file.name}$CORRUPT_BACKUP_INFIX$nowMillis", listOf("")))
    if (file.length() > maxBytes) {
        // Not copied (too large to copy whole), and not left either: the empty settings written next went over the only
        // copy. Moved aside whole, which needs no room; the copies already there stay.
        if (file.renameTo(backup)) {
            Logger.e(RECOVERY_LOG_TAG, "The damaged settings file is over $maxBytes bytes; moved it aside whole")
            return backup
        }
        throw java.io.IOException("Could not move the damaged settings file (over $maxBytes bytes) aside")
    }
    val earlier = file.parentFile?.listFiles { candidate ->
        candidate.name.startsWith("${file.name}$CORRUPT_BACKUP_INFIX") && candidate.name != backup.name
    }.orEmpty().sortedByDescending { it.name.substringAfterLast(CORRUPT_BACKUP_INFIX).substringBefore('-').toLongOrNull() ?: 0L }
    // The oldest copy is always kept: it may be the only whole one (later copies are of files already recovered
    // in part). The newest others make up the rest.
    (earlier.dropLast(1).drop(MAX_CORRUPT_BACKUPS - 2)).forEach { it.delete() }
    // A copy that fails half way is removed. Then the damaged file itself is moved aside (a rename needs no room),
    // so the recovered settings written next never go over the only copy of it.
    val copied = runCatching { copy(file, backup) }.onFailure { backup.delete() }
    if (copied.isFailure) {
        if (file.renameTo(backup)) {
            Logger.e(RECOVERY_LOG_TAG, "Could not copy the damaged settings file; moved it aside", copied.exceptionOrNull())
            return backup
        }
        copied.getOrThrow()
    }
    return backup
}

private fun MutablePreferences.putRecovered(key: String, value: RecoveredPreference) {
    when (value) {
        is RecoveredPreference.BooleanValue -> this[booleanPreferencesKey(key)] = value.value
        is RecoveredPreference.StringValue -> this[stringPreferencesKey(key)] = value.value
        is RecoveredPreference.IntValue -> this[intPreferencesKey(key)] = value.value
        is RecoveredPreference.LongValue -> this[longPreferencesKey(key)] = value.value
        is RecoveredPreference.FloatValue -> this[floatPreferencesKey(key)] = value.value
        is RecoveredPreference.DoubleValue -> this[doublePreferencesKey(key)] = value.value
        is RecoveredPreference.StringSetValue -> this[stringSetPreferencesKey(key)] = value.value
        is RecoveredPreference.BytesValue -> this[byteArrayPreferencesKey(key)] = value.value
    }
}
