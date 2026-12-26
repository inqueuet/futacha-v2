package com.valoser.futacha.shared.ui.toshiaki

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * SEC-03: the one way a file of the app becomes a content URI for another app. The provider's `files-path futacha/`
 * cannot be narrowed to fixed folders (a manual save may go to a folder the user named), so the folders that are never
 * shared are refused here.
 *
 * Gemini 12-07 M-09: the app's `private/...` paths resolve to `files/futacha/...` (AndroidFileSystem), so the cookie
 * jar is `files/futacha/cookies/cookies.json`; only `futacha/private/cookies` was refused, which nothing uses. The
 * jar, the history and its deletions, the patrols' cursors, the post screen's kept attachments and drawings and the
 * ZIP work folders are refused now; a path that cannot be made canonical is refused too.
 */
/**
 * Gemini 12-07 r2 R2-M06: the URI another app is given read access to for [path]: a file path through
 * [futachaShareUri], a `content://` URI as it is (a file saved to a folder the user chose) unless it is one of the
 * app's own providers - that one would hand out, with the app's own grant, a file the checks above refuse.
 */
internal suspend fun futachaShareUriFor(context: Context, path: String): Uri {
    if (!path.startsWith("content://")) return futachaShareUri(context, File(path))
    val uri = Uri.parse(path)
    // Asks the package manager for the provider's owner: off the caller's thread, as the path's checks.
    val own = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        isOwnProvider(context, com.valoser.futacha.shared.util.contentProviderAuthority(uri.authority))
    }
    require(!own) { "this file is not shared" }
    return uri
}

/**
 * Whether a file another app hands this app in a share ([uri]) may be read. Another app's provider: yes, its own grant
 * decides. This app's own providers: only a picture or a video it would share itself, outside every never-shared folder,
 * decided on the file the provider really opens (resolved through its descriptor, so a link or another name of the same
 * file obeys the same rule). The app reads its own provider with its own rights: another app could otherwise hand it the
 * address of a private picture (a kept attachment, a drawing being recovered, the wallpaper) and have it attached.
 */
fun receivedShareReadable(context: Context, uri: Uri): Boolean {
    val authority = com.valoser.futacha.shared.util.contentProviderAuthority(uri.authority) ?: return false
    if (!isOwnProvider(context, authority)) return true
    val type = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
    val file = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { File(android.system.Os.readlink("/proc/self/fd/${it.fd}")) }
    }.getOrNull()
    return receivedOwnFileReadable(type, file) { isNeverShared(context, it) }
}

/** The rule of [receivedShareReadable] for the app's own provider, from what it found: no file found, no read. */
internal fun receivedOwnFileReadable(type: String, file: File?, neverShared: (File) -> Boolean): Boolean =
    (type.startsWith("image/") || type.startsWith("video/")) && file != null && !neverShared(file)

private fun isOwnProvider(context: Context, authority: String?): Boolean {
    if (authority.isNullOrEmpty()) return true
    val pkg = context.packageName
    if (authority.split(';').any { it == pkg || it.startsWith("$pkg.") }) return true
    val owner = runCatching { context.packageManager.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
    return owner == pkg
}

/**
 * A file's content URI, made on the IO thread whatever thread asks (the checks and the provider make the path canonical,
 * reading the disk): suspending, so no click makes one on the main thread.
 */
internal suspend fun futachaShareUri(context: Context, file: File): Uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    require(!isNeverShared(context, file)) { "this file is not shared" }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

internal fun isNeverShared(context: Context, file: File): Boolean {
    val canonical = runCatching { file.canonicalFile }.getOrElse { return true }
    val base = runCatching { context.filesDir.canonicalFile }.getOrElse { return true }
    if (NEVER_SHARED_DIRECTORIES.any { relative ->
            val directory = File(base, relative)
            canonical == directory || canonical.path.startsWith(directory.path + File.separator)
        }) return true
    // Gemini 12-07 r2 Low: a file being written (AndroidFileSystem's tmp_*.tmp, next to the history files too) and the
    // saved threads' purge marker are never shared, wherever they are.
    if (canonical.name.startsWith("tmp_") && canonical.name.endsWith(".tmp")) return true
    if (canonical.name.endsWith(".purge-cutoff")) return true
    // A file named with one of the prefixes directly in its folder (history_refresh_cursor_<board>.json).
    return NEVER_SHARED_NAME_PREFIXES.any { relative ->
        val prefix = File(base, relative)
        canonical.parentFile == prefix.parentFile && canonical.name.startsWith(prefix.name)
    }
}

internal val NEVER_SHARED_DIRECTORIES = listOf(
    // Every private/... place the code names (NeverSharedArchitectureTest).
    "futacha/cookies",
    "futacha/private/cookies",
    "futacha/history_store",
    "futacha/history_tombstones.json",
    "futacha/history_tombstones.json.backup",
    "futacha/site_refresh_pause.json",
    "futacha/compat_post_attachments",
    "futacha/compat_drawing_recovery",
    "futacha/zip-staging",
    "futacha/zip-resume",
    "futacha/saved-media",
    "futacha/history_tombstones.json.unreadable",
    "futacha/history_other_mode_opens.json",
    "futacha/history_other_mode_opens.json.backup",
    "futacha/history_other_mode_opens.json.unreadable",
    "futacha/futaber_favorites",
    "futacha/futaber_pasteboard",
    "futacha/futaber_wallpaper",
    "futacha/edit_sessions",
    "futacha/kept_attachments",
    "futacha/aimoge_extras",
    "futacha/history_rescue",
    "futacha/futaber_mht_cache",
    "futacha/futaber_mht_tab_media",
    "futacha/compat_font",
)

internal val NEVER_SHARED_NAME_PREFIXES = listOf("futacha/history_refresh_cursor", "futacha/aimoge_refresh_cursor")
