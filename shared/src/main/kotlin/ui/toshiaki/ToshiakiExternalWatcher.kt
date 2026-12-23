@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki


import androidx.compose.runtime.Composable
import androidx.core.net.toUri
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.classic.FoundPatrolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * A crawl-log row supplied by the built-in watcher or optional にじろぐ provider.
 * Neither source is derived from the browsing history.
 */
internal data class ToshiakiExternalWatcherEntry(
    val key: String,
    val active: Boolean,
    val title: String,
    val replyCount: Int,
    val threadUrl: String,
    val categoryUrl: String? = null,
    val thumbnailUrl: String? = null,
    val extractedKeyword: String? = null,
    val boardKey: String? = null,
    val boardName: String? = null,
    val boardUrl: String? = null,
    val updatedAtEpochMillis: Long = 0L,
    val insertedAtEpochMillis: Long = 0L,
    /** What a delete of this row names, from where it was read; null when it cannot be named (no にじろぐ key). */
    val shown: ShownPatrolResult? = null
)

/**
 * A patrol result as a list showed it, and the only thing a delete takes: the source it was read from, and its identity
 * there. A delete goes to that source, whatever is chosen since, and removes that row and no other.
 */
internal sealed interface ShownPatrolResult {
    /** The app's own result: its address and when it was found (a result found again since is another one). */
    data class InApp(val found: FoundPatrolResult) : ShownPatrolResult
    /** にじろぐ's row, by its key as the provider gave it (not trimmed, never made from the address). */
    data class InNijilog(val providerKey: String) : ShownPatrolResult
}

/** What a delete did: [NothingDeleted] when the source had no row left to remove (gone already, or never there). */
internal enum class PatrolDeleteOutcome { Deleted, NothingDeleted }

internal data class ToshiakiExternalWatcherSnapshot(
    val installed: Boolean = false,
    val available: Boolean = false,
    val message: String? = null,
    val entries: List<ToshiakiExternalWatcherEntry> = emptyList(),
    /** The list is にじろぐ's (another app's rows), not the app's own patrol. */
    val fromNijilog: Boolean = false
)

/**
 * A source of patrol results. There is no delete by address and no "delete everything": a delete names rows a list
 * showed, so it removes what the person saw, from where it was read.
 */
internal interface ToshiakiExternalWatcher {
    /** The list to show: again on each change of the app's own results, once per collection for にじろぐ. */
    fun observe(): Flow<Result<ToshiakiExternalWatcherSnapshot>>
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun delete(shown: ShownPatrolResult): Result<PatrolDeleteOutcome>
    /** "すべて削除" of a shown list: [shown] (the rows it showed that can be named), no more. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome>
    fun openManager(): Result<Unit>
}

private const val WATCHER_PACKAGE = "jp.andosan.futabawatcher"
private const val WATCHER_PROVIDER = "content://jp.andosan.futabawatcher.provider/crawl"
private const val WATCHER_PLAY_URL = "https://play.google.com/store/apps/details?id=$WATCHER_PACKAGE"
private const val MAX_WATCHER_ROWS = 100

private class AndroidCompatExternalWatcher(
    context: Context
) : ToshiakiExternalWatcher {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    private val providerUri = WATCHER_PROVIDER.toUri()

    private fun isInstalled(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(WATCHER_PACKAGE, PackageManager.GET_META_DATA)
    }.isSuccess

    override fun observe(): Flow<Result<ToshiakiExternalWatcherSnapshot>> = flow { emit(load()) }

    private suspend fun load(): Result<ToshiakiExternalWatcherSnapshot> = withContext(Dispatchers.IO) {
        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
            if (!isInstalled()) {
                return@runSuspendCatchingPreservingCancellation ToshiakiExternalWatcherSnapshot(
                    message = "にじろぐ(仮) 未インストール",
                    fromNijilog = true
                )
            }
            // On a worker of its own: cancelling stops the other app's query instead of waiting on it
            // (OutsideDocuments).
            try {
                com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_QUESTION_WAIT) { kotlinx.coroutines.runInterruptible {
                query(context.contentResolver, providerUri, null, "datInsert desc") { rows ->
                    val entries = buildList {
                        // The drawer renders at most 100 rows. Do not materialize an
                        // unbounded third-party provider table into memory when a
                        // stale watcher database has accumulated years of crawl
                        // results (ANR/OOM guard).
                        while (size < MAX_WATCHER_ROWS && rows.moveToNext()) {
                            add(readEntry(rows))
                        }
                    }
                    ToshiakiExternalWatcherSnapshot(
                        installed = true,
                        available = true,
                        entries = entries,
                        fromNijilog = true
                    )
                }
                } }.getOrThrow() ?: ToshiakiExternalWatcherSnapshot(
                    installed = true,
                    message = "にじろぐ(仮) バージョンが古い？",
                    fromNijilog = true
                )
            } catch (_: SQLiteException) {
                ToshiakiExternalWatcherSnapshot(
                    installed = true,
                    message = "にじろぐ(仮) 初期化されていない",
                    fromNijilog = true
                )
            }
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun delete(shown: ShownPatrolResult): Result<PatrolDeleteOutcome> = deleteShown(listOf(shown))

    /**
     * Removes the rows of [shown] by their keys, and no others. Before, "すべて削除" asked にじろぐ to remove every row with a
     * key (`strKey != ''`), rows past the 100 shown and rows found after the list was read included, under a
     * confirmation that spoke of the app's own results.
     *
     * On a worker of its own, like the query: cancelling stops the other app's delete instead of waiting on it, and an
     * app that does not answer holds only one of the capped places (OutsideDocuments).
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome> = withContext(Dispatchers.IO) {
        com.valoser.futacha.shared.util.resultCatching {
            val keys = shown.map { row ->
                require(row is ShownPatrolResult.InNijilog) { "アプリ内巡回の結果は、にじろぐ(仮) から削除できません" }
                row.providerKey
            }.distinct()
            if (keys.isEmpty()) return@resultCatching Result.success(PatrolDeleteOutcome.NothingDeleted)
            check(isInstalled()) { "にじろぐ(仮) がインストールされていません" }
            val removed = keys.chunked(MAX_WATCHER_ROWS).sumOf { chunk ->
                com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_QUESTION_WAIT) {
                    kotlinx.coroutines.runInterruptible {
                        context.contentResolver.delete(providerUri, nijilogKeySelection(chunk.size), chunk.toTypedArray())
                    }
                }.getOrThrow()
            }
            Result.success(if (removed > 0) PatrolDeleteOutcome.Deleted else PatrolDeleteOutcome.NothingDeleted)
        }
    }

    override fun openManager(): Result<Unit> = runCatching {
        // The other app's launcher entry, resolved by the start itself: asking the package manager first was a call to
        // the system on the main thread. Not there, the start fails and its store page opens instead.
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(WATCHER_PACKAGE)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            val fallback = Intent(Intent.ACTION_VIEW, WATCHER_PLAY_URL.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }

    private fun readEntry(cursor: Cursor): ToshiakiExternalWatcherEntry {
        fun string(name: String): String? = cursor.getColumnIndex(name)
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getString)
            ?.trim()
            ?.takeIf(String::isNotEmpty)

        fun int(name: String): Int = string(name)?.toIntOrNull() ?: 0
        fun epochMillis(name: String): Long = (string(name)?.toLongOrNull() ?: 0L) * 1_000L

        // The key as にじろぐ gave it: a delete names the row by it, so it is neither trimmed nor made from the address.
        val providerKey = cursor.getColumnIndex("strKey").takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getString)?.takeIf(String::isNotEmpty)
        return ToshiakiExternalWatcherEntry(
            key = string("strKey").orEmpty().ifBlank { string("strThreadUrl").orEmpty() },
            active = int("intThreadActive") == 1,
            // The watcher provider follows the legacy reference app's intent-extra
            // names. Older watcher builds exposed the shorter aliases, so
            // keep them only as a compatibility fallback. Reading strTitle /
            // strRes first was the reason every external entry appeared as
            // No.<thread> with 0レス (#37).
            title = string("strThreadTitle") ?: string("strTitle").orEmpty(),
            replyCount = string("strThreadRes")?.toIntOrNull()
                ?: string("strRes")?.toIntOrNull()
                ?: 0,
            threadUrl = string("strThreadUrl").orEmpty(),
            categoryUrl = string("strThreadImageCat"),
            thumbnailUrl = string("strThreadImageThumb"),
            extractedKeyword = string("strKeywordExtract"),
            boardKey = string("strBoardKey"),
            boardName = string("strBoardName"),
            boardUrl = string("strBoardUrl"),
            updatedAtEpochMillis = epochMillis("datUpdate"),
            insertedAtEpochMillis = epochMillis("datInsert"),
            shown = providerKey?.let(ShownPatrolResult::InNijilog)
        )
    }
}

/** The rows of [count] keys, by equality only: a delete sent to にじろぐ names each row it removes. */
internal fun nijilogKeySelection(count: Int): String {
    require(count in 1..MAX_WATCHER_ROWS) { "keys: $count" }
    return "strKey IN (" + List(count) { "?" }.joinToString(",") + ")"
}

/**
 * The built-in log is the default on every platform. Android can additionally
 * select the optional legacy provider without merging either source with history.
 */
@Composable
internal fun rememberCompatExternalWatcher(
    store: com.valoser.futacha.shared.classic.ClassicStore
): ToshiakiExternalWatcher {
    val context = LocalContext.current
    return remember(context, store) { ToshiakiSelectableWatcher(store, AndroidCompatExternalWatcher(context.applicationContext)) }
}
