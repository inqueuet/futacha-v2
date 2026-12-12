package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot

// Thread snapshot rows of the store: the saved copies, their quota and their access times. Split out of AndroidCompatibilityStore; the store calls
// them inside its transactions.

internal fun ClassicSql.applyThreadSnapshotRead(read: ThreadSnapshotRead, now: Long) {
    read.corruptPositions.forEach { position ->
        // Keep the stored cache size in step with the removed row.
        execSQL(
            """UPDATE compat_thread_snapshot SET byte_count=MAX(0, byte_count - COALESCE((
                    SELECT length(CAST(post_json AS BLOB)) FROM compat_post
                    WHERE tab_key=? AND revision=? AND position=?),0))
                    WHERE tab_key=? AND revision=?""".trimIndent(),
            arrayOf<Any>(read.tabKey, read.revision, position, read.tabKey, read.revision)
        )
        delete(
            "compat_post",
            "tab_key=? AND revision=? AND position=?",
            arrayOf(read.tabKey, read.revision.toString(), position.toString())
        )
    }
    // The body may have been saved or evicted since the read.
    val exists = longForQuery(
        "SELECT EXISTS(SELECT 1 FROM compat_thread_snapshot WHERE tab_key=?)",
        arrayOf(read.tabKey)
    ) != 0L
    if (!exists) {
        removeThreadSnapshotAccess(read.tabKey)
    } else if (read.snapshot != null) {
        putThreadSnapshotAccess(read.tabKey, now)
    }
}

/** Same effective access time as [readThreadSnapshotCacheRows]. */
internal fun ClassicSql.hasThreadSnapshotAccessedSince(tabKey: String, accessedAt: Long): Boolean =
    longForQuery(
        """SELECT EXISTS(SELECT 1 FROM compat_thread_snapshot s
                LEFT JOIN compat_metadata m ON m.key = ? || s.tab_key
                WHERE s.tab_key <> ? AND COALESCE(CAST(m.value AS INTEGER), s.fetched_at) >= CAST(? AS INTEGER))""".trimIndent(),
        arrayOf(THREAD_SNAPSHOT_ACCESS_PREFIX, tabKey, accessedAt.toString())
    ) != 0L

internal fun ClassicSql.threadSnapshotCacheTotalBytes(): Long = longForQuery(
    "SELECT COALESCE(SUM(byte_count),0) FROM compat_thread_snapshot",
    null
)

/** byte_count is written with each snapshot; the access time comes from the same join. */
internal fun ClassicSql.readThreadSnapshotCacheRows(): List<ThreadSnapshotCacheRow> = rawQuery(
        """SELECT s.tab_key,s.fetched_at,s.byte_count,m.value
                FROM compat_thread_snapshot s
                LEFT JOIN compat_metadata m ON m.key = ? || s.tab_key""".trimIndent(),
        arrayOf(THREAD_SNAPSHOT_ACCESS_PREFIX)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    ThreadSnapshotCacheRow(
                        tabKey = cursor.getString(0),
                        byteCount = cursor.getLong(2),
                        lastAccessedAt = cursor.getNullableString(3)?.toLongOrNull() ?: cursor.getLong(1)
                    )
                )
            }
        }
    }

internal fun ClassicSql.repairThreadSnapshotCache() {
    execSQL(
        """DELETE FROM compat_post
                WHERE NOT EXISTS (
                    SELECT 1 FROM compat_thread_snapshot s
                    WHERE s.tab_key=compat_post.tab_key AND s.revision=compat_post.revision
                )""".trimIndent()
    )
    val live = query(
        "compat_thread_snapshot",
        arrayOf("tab_key"),
        null,
        null,
        null,
        null,
        null
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    val orphanAccessKeys = query(
        "compat_metadata",
        arrayOf("key"),
        "key LIKE ?",
        arrayOf("$THREAD_SNAPSHOT_ACCESS_PREFIX%"),
        null,
        null,
        null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val key = cursor.getString(0)
                val tabKey = key.removePrefix(THREAD_SNAPSHOT_ACCESS_PREFIX)
                if (tabKey !in live) add(key)
            }
        }
    }
    orphanAccessKeys.forEach { key -> delete("compat_metadata", "key=?", arrayOf(key)) }
}

internal fun ClassicSql.deleteThreadSnapshotBody(tabKey: String) {
    delete("compat_post", "tab_key=?", arrayOf(tabKey))
    delete("compat_thread_snapshot", "tab_key=?", arrayOf(tabKey))
    update(
        "compat_tab",
        ContentValues().apply { put("snapshot_revision", 0L) },
        "tab_key=?",
        arrayOf(tabKey)
    )
    removeThreadSnapshotAccess(tabKey)
}

internal fun ClassicSql.putThreadSnapshotAccess(tabKey: String, timestamp: Long) {
    putMetadata(THREAD_SNAPSHOT_ACCESS_PREFIX + tabKey, timestamp.toString())
}

internal fun ClassicSql.threadSnapshotAccess(tabKey: String): Long? =
    metadataValue(THREAD_SNAPSHOT_ACCESS_PREFIX + tabKey)?.toLongOrNull()

internal fun ClassicSql.removeThreadSnapshotAccess(tabKey: String) {
    delete("compat_metadata", "key=?", arrayOf(THREAD_SNAPSHOT_ACCESS_PREFIX + tabKey))
}

internal class ImagePhashRow(val key: String, val value: String, val rowId: Long)

internal class ThreadSnapshotRead(
    val tabKey: String,
    val snapshot: ClassicThreadSnapshot?,
    val accessedAt: Long?,
    val isMostRecentlyAccessed: Boolean = false,
    val revision: Long = 0L,
    val corruptPositions: List<Int> = emptyList()
)

/**
 * Matches the SQL backfill in [ClassicDatabaseSchema.migration11To12]:
 * UTF-8 bytes of the post JSON and text columns plus a fixed row overhead.
 */
internal fun threadSnapshotByteCount(snapshot: ClassicThreadSnapshot, postJsons: List<String>): Long =
    postJsons.sumOf(String::utf8ByteCount) +
        snapshot.tabKey.utf8ByteCount() +
        (snapshot.boardTitle?.utf8ByteCount() ?: 0L) +
        (snapshot.expiresAtLabel?.utf8ByteCount() ?: 0L) +
        (snapshot.deletedNotice?.utf8ByteCount() ?: 0L) +
        THREAD_SNAPSHOT_ROW_OVERHEAD_BYTES

private const val THREAD_SNAPSHOT_ROW_OVERHEAD_BYTES = 32L

private fun String.utf8ByteCount(): Long {
    var count = 0L
    var index = 0
    while (index < length) {
        val char = this[index]
        count += when {
            char.code < 0x80 -> 1L
            char.code < 0x800 -> 2L
            char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate() -> {
                index += 1
                4L
            }
            else -> 3L
        }
        index += 1
    }
    return count
}

internal data class ThreadSnapshotCacheRow(
    val tabKey: String,
    val byteCount: Long,
    val lastAccessedAt: Long
)
