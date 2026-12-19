package com.valoser.futacha.shared.ui.picker

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import com.valoser.futacha.shared.ui.board.normalizeFileManagerPackageName

/**
 * ファイラーアプリの情報
 * @property packageName パッケージ名
 * @property label 表示名
 */
data class FileManagerApp(
    val packageName: String,
    val label: String
)

/**
 * デバイスにインストールされている利用可能なファイラーアプリの一覧を取得
 * @param packageManager PackageManager
 * @return ファイラーアプリのリスト
 */
fun getAvailableFileManagers(packageManager: PackageManager): List<FileManagerApp> {
    return when (val listing = listFileManagers(packageManager)) {
        is FileManagerListing.Found -> listing.apps
        FileManagerListing.Unavailable -> emptyList()
    }
}

/** What the picker found: the apps (one whose label could not be read is left out), or nothing readable at all. */
sealed interface FileManagerListing {
    /**
     * [complete] only when every query answered and every app found had a label read: a list with a part missing is
     * shown but never kept as the list (it is asked again at the next opening). No default: each listing says which.
     */
    data class Found(val apps: List<FileManagerApp>, val complete: Boolean) : FileManagerListing

    /** Every query failed: not "no file manager", but a list that could not be read (tried again, never cached). */
    data object Unavailable : FileManagerListing
}

/** [getAvailableFileManagers]'s listing, telling a list that could not be read from an empty one. */
fun listFileManagers(packageManager: PackageManager): FileManagerListing = collectFileManagers(
    queries = fileManagerIntents(),
    query = { intent ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }
    },
    packageOf = { info: ResolveInfo -> info.activityInfo?.packageName },
    labelOf = { info: ResolveInfo -> info.loadLabel(packageManager).toString() },
)

/**
 * The file managers from [queries]: each query and each candidate's label may fail on its own (an app being removed or
 * updated, a broken label), and one failure leaves out only that query or that app. Before, one app's failure while
 * the list was read failed the whole picker. Only when every query failed is the list [FileManagerListing.Unavailable].
 */
internal fun <Q, R> collectFileManagers(
    queries: List<Q>,
    query: (Q) -> List<R>,
    packageOf: (R) -> String?,
    labelOf: (R) -> String,
): FileManagerListing {
    var answered = 0
    var complete = true
    val found = queries.flatMap { q ->
        try {
            query(q).also { answered++ }
        } catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) { // the package manager's failures
            com.valoser.futacha.shared.util.Logger.w("FileManagerPicker", "A query failed: ${failure::class.simpleName}")
            complete = false
            emptyList()
        }
    }
    if (answered == 0 && queries.isNotEmpty()) return FileManagerListing.Unavailable
    // The candidates of each app, in the order found; the duplicates go only once a label is read, so an app whose first
    // candidate's label broke is still listed through another of its candidates.
    val byPackage = LinkedHashMap<String, MutableList<R>>()
    for (info in found) {
        val packageName = normalizeFileManagerPackageName(runCatching { packageOf(info) }.getOrNull()) ?: continue
        byPackage.getOrPut(packageName) { mutableListOf() } += info
    }
    val apps = byPackage.mapNotNull { (packageName, candidates) ->
        val label = candidates.firstNotNullOfOrNull { info ->
            try {
                labelOf(info)
            } catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) { // the app went or its label broke
                com.valoser.futacha.shared.util.Logger.w("FileManagerPicker", "A label failed: ${failure::class.simpleName}")
                null
            }
        }
        if (label == null) complete = false
        label?.let { FileManagerApp(packageName, it) }
    }
    return FileManagerListing.Found(apps, complete)
}

/** The intents the picker asks the package manager about (devices and file managers answer different ones). */
private fun fileManagerIntents(): List<Intent> = listOf(
    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply { addCategory(Intent.CATEGORY_DEFAULT) },
    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_DEFAULT)
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    },
    Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    },
    Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_APP_FILES) } // 一般的なファイラー向けカテゴリ
)
