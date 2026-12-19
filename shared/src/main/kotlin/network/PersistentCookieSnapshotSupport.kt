package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal data class PersistentCookieSnapshotLoadResult(
    val cookies: List<StoredCookie>,
    val revision: Long,
    val restoredFromBackup: Boolean,
    /** The file's [StoredCookieFile.version]: one newer than [PERSISTENT_COOKIE_FILE_VERSION] is never written over. */
    val version: Int = PERSISTENT_COOKIE_FILE_VERSION,
)

/** The version of the cookie file this app writes and reads. */
internal const val PERSISTENT_COOKIE_FILE_VERSION = 1

internal suspend fun decodePersistentCookieSnapshotOrNull(
    json: Json,
    content: String,
    path: String,
    isBackup: Boolean,
    logTag: String
): PersistentCookieSnapshotLoadResult? {
    return try {
        val parsed = withContext(AppDispatchers.parsing) {
            json.decodeStored<StoredCookieFile>(content)
        }
        PersistentCookieSnapshotLoadResult(
            cookies = parsed.cookies,
            revision = normalizePersistentCookieSnapshotRevision(parsed.revision),
            restoredFromBackup = isBackup,
            version = parsed.version,
        )
    } catch (error: SerializationException) {
        Logger.secretFailure(logTag, "Parsing the cookie file at '$path'", error)
        null
    }
}

internal fun normalizePersistentCookieSnapshotRevision(revision: Long): Long {
    // Revisions only order writes within this process. A corrupt near-overflow
    // value would otherwise wrap on the next cookie update and permanently
    // prevent newer snapshots from being persisted.
    return revision.takeIf { it in 0L..Long.MAX_VALUE - 1_000_000L } ?: 0L
}

internal fun shouldPersistCookieSnapshotRevision(
    persistedRevision: Long,
    snapshotRevision: Long
): Boolean {
    return snapshotRevision > persistedRevision
}
