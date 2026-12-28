package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.finishOnceAsked
import com.valoser.futacha.shared.network.cookie.webViewSetCookies
import com.valoser.futacha.shared.network.cookie.webViewCookiesToStore
import com.valoser.futacha.shared.network.cookie.webViewCookiePairs
import com.valoser.futacha.shared.network.cookie.WebViewCookieOut
import com.valoser.futacha.shared.network.cookie.WebViewCookieImport
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.cookie.CookieEncoding
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.network.cookie.GMTDate

/**
 * The WebView's own cookie store (process-wide, kept on disk by the WebView): the image search's pages carry what it
 * holds, the copies this app put there and the search sites' own. A delete of the jar deletes there too, or a cookie
 * the person deleted went on being sent from the WebView. Given at every [CookieRepository], no default: Android's
 * ([com.valoser.futacha.shared.ui.web.AndroidWebViewCookies]) in the app, a test's elsewhere.
 */
interface WebViewCookies {
    /** Removes every cookie of the WebView's store; returns once the store says it is done. Throws when it cannot. */
    suspend fun removeAll()

    /** Removes the cookie [name] of [domain] and [path] from the WebView's store, whether it was set for the host only or the domain. */
    suspend fun remove(domain: String, path: String, name: String)

    /** The `name=value` header the WebView itself would send to [url], or null: no attribute can be read. */
    suspend fun requestHeaderFor(url: String): String?
}

/**
 * The app's cookie jar and every change of it. A delete or a clear goes to the WebView's store first, then to the jar
 * (CookieRepositoryTest): when the WebView's part fails nothing of the jar went, the failure is told and the person
 * can try again (futacha's clear-all button is always shown, see CookieClearAll). Nothing else clears the jar
 * (AndroidApiPlacesArchitectureTest).
 */
class CookieRepository(
    private val storage: PersistentCookieStorage,
    private val webViewCookies: WebViewCookies,
) {
    /** Every cookie, for the person to see; fails while the cookie file cannot be read (see [requestCookies]). */
    suspend fun listCookies(): List<StoredCookie> = storage.listCookies()

    /** The cookies requests carry now, for code that picks or sets one; never fails for a file not read yet. */
    suspend fun requestCookies(): List<StoredCookie> = storage.requestCookies()

    /** Cookies that the shared HTTP client would attach to [requestUrl]. */
    suspend fun getCookiesFor(requestUrl: String): List<Cookie> {
        val parsedUrl = Url(requestUrl)
        return storage.get(parsedUrl)
    }

    /** The Set-Cookie values that put the jar's cookies for [pageUrl] into a WebView, attributes kept (see [webViewSetCookies]). */
    suspend fun webViewCookiesFor(pageUrl: String): List<WebViewCookieOut> =
        webViewSetCookies(storage.cookiesFor(pageUrl), kotlin.time.Clock.System.now().toEpochMilliseconds())

    /**
     * Stores what a WebView's `name=value` [header] for [pageUrl] says, never widening a cookie (see
     * [webViewCookiesToStore]); the number stored.
     */
    suspend fun importWebViewCookies(pageUrl: String, header: String?): Int = finishOnceAsked {
        val parsedUrl = runCatching { Url(pageUrl) }.getOrElse { return@finishOnceAsked 0 }
        if (parsedUrl.protocol.name !in setOf("http", "https")) return@finishOnceAsked 0
        // The decision and the change are one locked step of the jar: a delete or a clear before it leaves nothing to
        // change, and one after it wins (earlier the jar was read, then changed in a transaction of its own, whose
        // commit brought a cleared cookie back).
        return@finishOnceAsked storage.updateHeldValues(parsedUrl) { held ->
            webViewCookiesToStore(pageUrl, header, held).mapNotNull { (it as? WebViewCookieImport.Store)?.let { store -> store.held to store.value } }
                .toMap()
        }
    }

    /**
     * What the WebView would send to [url], for requests that carry it themselves
     * ([com.valoser.futacha.shared.network.RequestCookie]): a site's check passed in a page of the app is a cookie of the
     * WebView's, whose scope and lifetime cannot be read. It is asked anew for each write and never kept in the jar, so
     * it lives as long as the WebView keeps it and no longer. Names and values the jar would not send are left out.
     */
    suspend fun webViewPairsFor(url: String): List<Pair<String, String>> =
        com.valoser.futacha.shared.network.cookie.webViewCookiePairs(webViewCookies.requestHeaderFor(url)).filter { (name, value) ->
            com.valoser.futacha.shared.network.isPersistentCookieNameAllowed(name) && com.valoser.futacha.shared.network.isPersistentCookieValueAllowed(value)
        }

    /**
     * Stores a cookie using the same persistent jar as the board client.  This is
     * intentionally exposed for the legacy compatibility screen's ptmt editor;
     * the value never passes through analytics or logging.
     */
    suspend fun setCookie(
        requestUrl: String,
        name: String,
        value: String,
        domain: String,
        path: String = "/",
        expiresAtMillis: Long? = null,
        importedWithoutScope: Boolean = false
    ): Unit = finishOnceAsked {
        val parsedUrl = Url(requestUrl)
        val add: suspend (Url, Cookie) -> Unit = if (importedWithoutScope) storage::addImportedCookie else storage::addCookie
        add(
            parsedUrl,
            Cookie(
                name = name,
                value = value,
                encoding = CookieEncoding.RAW,
                expires = expiresAtMillis?.let(::GMTDate),
                domain = domain,
                path = path
            )
        )
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteCookie(domain: String, path: String, name: String): Unit = finishOnceAsked {
        webViewCookies.remove(domain, path, name)
        storage.removeCookie(domain, path, name)
    }

    /**
     * Takes a cookie out of the jar only, for a value set right after it (the board's catalog layout): not a delete the
     * person asked for, so the WebView's store is not touched (it gets the new value with the next cookies it is given,
     * and a board load never waits for the WebView).
     */
    suspend fun removeBeforeReplacing(domain: String, path: String, name: String): Unit = finishOnceAsked {
        storage.removeCookie(domain, path, name)
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearAll(): Unit = finishOnceAsked {
        webViewCookies.removeAll()
        storage.clearAll()
    }

    /**
     * Sets a cookie the person typed (the ptmt editor) and writes the jar to disk before it returns; fails when that
     * write fails. [setCookie] keeps a cookie in memory when the disk refuses it, which is right for a server's cookie but
     * told the person 「変更しました」 for a value that was gone after a restart. Screens set cookies only through this
     * (CookieSetAsAskedArchitectureTest).
     */
    suspend fun setCookieAsAsked(
        requestUrl: String,
        name: String,
        value: String,
        domain: String,
        path: String = "/",
        expiresAtMillis: Long? = null,
    ): Unit = finishOnceAsked {
        setCookie(requestUrl, name, value, domain, path, expiresAtMillis)
        flushPendingChanges()
    }

    /** Reports a local import's persistence failure without changing network-request behavior. */
    suspend fun flushPendingChanges(): Unit = finishOnceAsked {
        storage.flushPendingChanges()
    }

    suspend fun <T> commitOnSuccess(block: suspend () -> T): T {
        return storage.commitOnSuccess(block)
    }

    suspend fun <T> commitEvenOnFailure(block: suspend () -> T): T {
        return storage.commitEvenOnFailure(block)
    }

    suspend fun hasValidCookieFor(url: String, preferredNames: Set<String> = emptySet()): Boolean {
        val parsedUrl = runCatching { Url(url) }.getOrElse { return false }
        return storage.hasValidCookieFor(parsedUrl, preferredNames)
    }
}

/** The `name=value` pairs of a Cookie header, the last of a repeated name kept (an old settings backup's cookies). */
internal fun parseWebViewCookieHeader(header: String?): Map<String, String> = webViewCookiePairs(header).toMap()
