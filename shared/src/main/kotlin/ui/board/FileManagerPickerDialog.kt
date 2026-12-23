package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow

/**
 * ファイラーアプリ選択ダイアログ（Android実装）
 * デバイスにインストールされているファイラーアプリの一覧を表示し、
 * ユーザーが選択したファイラーを優先ファイラーとして設定できる
 */

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.valoser.futacha.shared.ui.picker.FileManagerApp
import com.valoser.futacha.shared.ui.picker.FileManagerListing
import com.valoser.futacha.shared.ui.picker.listFileManagers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * Platform-specific file manager picker dialog
 */
@Composable
fun FileManagerPickerDialog(
    onDismiss: () -> Unit,
    onFileManagerSelected: (packageName: String, label: String) -> Unit
) {
    val context = LocalContext.current
    val packageManager = context.packageManager
    // Asked again by the retry when the list could not be read.
    var attempt by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val fileManagers by produceState<FileManagerListing?>(initialValue = null, key1 = packageManager, key2 = attempt) {
        value = null
        value = loadCachedFileManagers(packageManager)
    }

    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ファイラーアプリを選択") },
        text = {
            val listing = fileManagers
            val resolvedFileManagers = (listing as? FileManagerListing.Found)?.apps
            when {
                listing == null -> {
                    Text("ファイラーアプリを読み込み中...")
                }
                listing == FileManagerListing.Unavailable -> {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("ファイラーアプリの一覧を読めませんでした。")
                        TextButton(onClick = { attempt++ }) { Text("もう一度読む") }
                    }
                }
                resolvedFileManagers.isNullOrEmpty() -> {
                    Text("利用可能なファイラーアプリが見つかりませんでした。")
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(resolvedFileManagers) { fileManager ->
                            FileManagerItem(
                                fileManager = fileManager,
                                onClick = {
                                    onFileManagerSelected(fileManager.packageName, fileManager.label)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル")
            }
        }
    ) }
}

/**
 * The apps of [listing] to keep for the next openings: only a list read whole. A list that could not be read, or was
 * read only in part (a query or a label failed), is shown but not kept, so the retry and the next opening ask again.
 */
internal fun fileManagerListToKeep(listing: FileManagerListing): List<com.valoser.futacha.shared.ui.picker.FileManagerApp>? =
    (listing as? FileManagerListing.Found)?.takeIf { it.complete }?.apps

private suspend fun loadCachedFileManagers(
    packageManager: android.content.pm.PackageManager
): FileManagerListing {
    val nowMillis = Clock.System.now().toEpochMilliseconds()
    synchronized(fileManagerCacheLock) {
        fileManagerPickerCachedValueOrNull(fileManagerCache, nowMillis)?.let { return FileManagerListing.Found(it, complete = true) }
    }
    val listing = withContext(Dispatchers.Default) { listFileManagers(packageManager) }
    val resolved = fileManagerListToKeep(listing) ?: return listing
    synchronized(fileManagerCacheLock) {
        fileManagerCache = FileManagerPickerCacheState(
            value = resolved,
            loadedAtMillis = Clock.System.now().toEpochMilliseconds()
        )
    }
    return listing
}

@Composable
private fun FileManagerItem(
    fileManager: FileManagerApp,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    // 2026-12-09: the icon is drawn at 48dp, so it is made at 48dp's pixels (it was 48px, blurred when scaled up).
    val iconSizePx = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.roundToPx() }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        val iconBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
            initialValue = null,
            key1 = fileManager.packageName,
            key2 = iconSizePx
        ) {
            value = loadCachedFileManagerIcon(
                packageManager = context.packageManager,
                packageName = fileManager.packageName,
                sizePx = iconSizePx
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            iconBitmap?.let { bitmap ->
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp)
                )
            }
            Column {
                Text(
                    text = fileManager.label,
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = fileManager.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private suspend fun loadCachedFileManagerIcon(
    packageManager: android.content.pm.PackageManager,
    packageName: String,
    sizePx: Int
): ImageBitmap? {
    // The app's last update is part of the key: an app updated with a new icon of the same size shows the new one.
    val updatedAt = withContext(Dispatchers.Default) {
        runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }.getOrNull()
    } ?: return null
    val cacheKey = fileManagerIconCacheKey(packageName, sizePx, updatedAt)
    synchronized(fileManagerIconCacheLock) {
        fileManagerIconCache[cacheKey]?.let { return it }
    }
    val bitmap = withContext(Dispatchers.Default) {
        runCatching {
            packageManager
                .getApplicationIcon(packageName)
                .toBitmap(sizePx.coerceAtLeast(1), sizePx.coerceAtLeast(1))
                .asImageBitmap()
        }.getOrNull()
    } ?: return null
    synchronized(fileManagerIconCacheLock) {
        fileManagerIconCache[cacheKey] = bitmap
        val keysToRemove = trimFileManagerIconCacheKeys(
            keysInAccessOrder = fileManagerIconCache.keys.toList(),
            maxEntries = FILE_MANAGER_ICON_CACHE_MAX_ENTRIES
        )
        keysToRemove.forEach(fileManagerIconCache::remove)
    }
    return bitmap
}

private val fileManagerCacheLock = Any()
private var fileManagerCache: FileManagerPickerCacheState<List<FileManagerApp>>? = null
private val fileManagerIconCacheLock = Any()
private val fileManagerIconCache = LinkedHashMap<String, ImageBitmap>(16, 0.75f, true)
