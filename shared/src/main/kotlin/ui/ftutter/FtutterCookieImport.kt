package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.network.cookie.WebViewCookieHeader
import com.valoser.futacha.shared.network.cookie.readWebViewCookieHeader
import kotlinx.coroutines.CancellationException

/** What became of a backup's usable cookies. */
internal class FtutterCookiesImported(val saved: Int, val alreadyThere: Int, val notKept: Int)

internal suspend fun ftutterImportCookies(repository: CookieRepository, pairs: Map<String, String>): FtutterCookiesImported {
    val additions = repository.commitOnSuccess {
        // The backup has no original host/path attributes. Keep every existing Futaba scope and
        // value rather than widening a host-only cookie or sending a second cookie with its name.
        val existing = repository.listCookies().filter {
            val domain = it.domain.lowercase().trimStart('.')
            domain == "2chan.net" || domain.endsWith(".2chan.net")
        }.mapTo(HashSet()) { it.name }
        val additions = pairs.filterKeys { it !in existing }
        additions.forEach { (name, value) ->
            repository.setCookie("https://www.2chan.net/", name, value, domain = "2chan.net", importedWithoutScope = true)
        }
        additions.keys
    }
    // A prior attempt may have updated RAM but failed to persist. Those names now look like
    // conflicts, so an explicit retry must verify durability even when it adds no new cookies.
    repository.flushPendingChanges()
    // Counted in the store once the change is in it (inside the change the list is still the earlier one): it refuses some
    // values without an answer (a text a request could not carry).
    val kept = repository.listCookies().mapTo(HashSet()) { it.name }
    val saved = additions.count { it in kept }
    return FtutterCookiesImported(saved, alreadyThere = pairs.size - additions.size, notKept = additions.size - saved)
}

internal data class FtutterBackupSupplementResult(
    val cookieSaved: Int = 0,
    val cookieSkipped: Int = 0,
    val cookieFailed: Boolean = false,
    val droppedMarks: Int = 0,
    val marksFailed: Boolean = false,
    /** Not usable (repeated, too long, unsafe text) or not kept by the store: none of them was moved. */
    val cookieRefused: Int = 0,
    /** The backup's cookies could not be checked whole: none was taken. */
    val cookiesUnchecked: Boolean = false
) {
    val incomplete: Boolean get() = cookieFailed || marksFailed
    val notices: List<String> get() = buildList {
        if (cookieSaved > 0) add("Cookie ${cookieSaved}件を保存しました")
        if (cookieSkipped > 0) add("既存Cookieと同名の${cookieSkipped}件は取り込まず、今の値と適用範囲を保持しました")
        if (cookieRefused > 0) add("使えないCookie ${cookieRefused}件は取り込めませんでした")
        if (cookiesUnchecked) add("Cookieは多すぎるため取り込めませんでした")
        if (cookieFailed) add("Cookieの取り込み・保存を完了できませんでした。他の項目の取り込みは続けました")
        if (marksFailed) add("マークの取り込みを完了できませんでした")
    }
}

/** Independent optional stages run after settings/boards/history have already been imported. */
internal suspend fun ftutterApplyBackupSupplements(
    cookieHeader: String?,
    repository: CookieRepository?,
    importMarks: suspend () -> Int
): FtutterBackupSupplementResult {
    val header = readWebViewCookieHeader(cookieHeader)
    val pairs = (header as? WebViewCookieHeader.Read)?.usable.orEmpty().toMap()
    var refused = (header as? WebViewCookieHeader.Read)?.refused?.size ?: 0
    var saved = 0
    var skipped = 0
    var cookieFailed = false
    if (pairs.isNotEmpty()) {
        try {
            val imported = ftutterImportCookies(checkNotNull(repository), pairs)
            saved = imported.saved
            skipped = imported.alreadyThere
            refused += imported.notKept
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Do not log the header or arbitrary exception messages from a cookie source.
            cookieFailed = true
        }
    }
    var droppedMarks = 0
    var marksFailed = false
    try {
        droppedMarks = importMarks()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        marksFailed = true
    }
    return FtutterBackupSupplementResult(saved, skipped, cookieFailed, droppedMarks, marksFailed, refused, header is WebViewCookieHeader.Refused)
}
