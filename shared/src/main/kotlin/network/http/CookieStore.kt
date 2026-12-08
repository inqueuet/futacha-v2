package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.StoredCookie

/**
 * The cookie jar seen from the HTTP port (Phase 10 design 10-3), without Ktor or OkHttp types.
 * `PersistentCookieStorage` implements it; the file format does not change.
 */
interface CookieStore {
    /** The cookies to send to [url] (expiry, domain, path and Secure applied). */
    suspend fun cookiesFor(url: String): List<StoredCookie>

    /** [cookiesFor] inside an explicit cookie [transaction] (10-4, the OkHttp interceptor); null: as [cookiesFor]. */
    suspend fun cookiesFor(url: String, transaction: Long?): List<StoredCookie> = cookiesFor(url)

    /**
     * Stores the `Set-Cookie` headers a response to [requestUrl] carried. [transaction] is the cookie transaction the
     * request belongs to (null: the caller's coroutine context decides, as with Ktor today).
     */
    suspend fun save(requestUrl: String, setCookieHeaders: List<String>, transaction: Long?)

    /**
     * A synchronous read from the in-memory copy of the committed cookies, for an OkHttp interceptor (10-4).
     * Empty until the jar was first loaded by a suspend call.
     */
    fun snapshotFor(url: String): List<StoredCookie>
}
