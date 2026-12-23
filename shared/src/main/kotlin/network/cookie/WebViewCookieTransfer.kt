package com.valoser.futacha.shared.network.cookie

import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.url.Url

/*
 * The one rule for cookies that cross between the app's cookie jar and a WebView, both ways.
 *
 * Into a WebView a cookie keeps every attribute that protects it: HttpOnly (a page's JavaScript cannot read it), Secure,
 * its Path, its Domain only when it is a domain cookie (a host-only cookie stays host-only), and no longer a lifetime
 * than it has left (Max-Age, rounded down). Earlier only the name, value, Path and Secure went in, so an HttpOnly cookie
 * became readable by the page's script and every cookie became a session cookie of the page's host.
 *
 * Out of a WebView only `name=value` pairs can be read (CookieManager.getCookie): the attributes are not there, and
 * none can be guessed without widening something (a page's path is the narrowest path the cookie may have, but the jar
 * keeps an expiry-less cookie for ever, longer than any session). So a pair only updates the value of the one cookie the
 * jar already holds by that name for the page, every attribute of the jar's own kept; a pair the jar does not know is
 * not stored. Earlier every pair became a host-only `/` cookie with no expiry, which replaced the attributes of the
 * jar's cookie of the same key and was sent to every path of the host. A name that appears twice, in the page's pairs
 * or in the jar for the page, is left as it is: which cookie it is cannot be told.
 */

/** A cookie ready for a WebView: a whole Set-Cookie value. Made only by [webViewSetCookies]. */
@JvmInline
value class WebViewSetCookie internal constructor(val header: String)

/** Why a cookie did not cross. */
enum class WebViewCookieRefusal {
    /** Its lifetime is over. */
    EXPIRED,
    /** Its name or value holds a character that would end or add an attribute (`;`, `,`, a control character). */
    UNSAFE_TEXT,
    /** The same name appears more than once, so which cookie is meant cannot be told. */
    AMBIGUOUS,
    /** The jar does not hold it, and a WebView does not tell a cookie's scope or lifetime. */
    UNKNOWN_SCOPE,
    /** The header is over [MAX_WEBVIEW_COOKIE_HEADER_CHARS]: it is not read at all. */
    HEADER_TOO_LARGE,
    /** The header has more than [MAX_WEBVIEW_COOKIE_PAIRS] pairs: none is taken. */
    TOO_MANY_PAIRS,
}

const val MAX_WEBVIEW_COOKIE_HEADER_CHARS = 64 * 1024
const val MAX_WEBVIEW_COOKIE_PAIRS = 128
const val MAX_WEBVIEW_COOKIE_NAME_CHARS = 128
const val MAX_WEBVIEW_COOKIE_VALUE_CHARS = 2_048

/**
 * A WebView's Cookie header, read in a fixed order so that nothing a safety decision needs is dropped before it: the size
 * of the whole header, then every pair, then the names of all of them counted, and only then each pair judged. A name
 * that appears twice is ambiguous even when one of its values is too long or past the pair limit (earlier those were
 * dropped first, and the other value went in as if it were the only one).
 */
sealed interface WebViewCookieHeader {
    /** The whole header refused: it could not be checked whole. */
    data class Refused(val reason: WebViewCookieRefusal) : WebViewCookieHeader

    /** [usable] pairs, each name once and every part plain; [refused] the names that are not, with why. */
    data class Read(val usable: List<Pair<String, String>>, val refused: List<Pair<String, WebViewCookieRefusal>>) :
        WebViewCookieHeader
}

fun readWebViewCookieHeader(header: String?): WebViewCookieHeader {
    if (header.isNullOrBlank()) return WebViewCookieHeader.Read(emptyList(), emptyList())
    if (header.length > MAX_WEBVIEW_COOKIE_HEADER_CHARS) return WebViewCookieHeader.Refused(WebViewCookieRefusal.HEADER_TOO_LARGE)
    // A part without `=` or with an empty name is no cookie (as before).
    val pairs = header.split(';').mapNotNull { part ->
        val separator = part.indexOf('=')
        val name = if (separator <= 0) "" else part.substring(0, separator).trim()
        if (name.isEmpty()) null else name to part.substring(separator + 1).trim()
    }
    if (pairs.size > MAX_WEBVIEW_COOKIE_PAIRS) return WebViewCookieHeader.Refused(WebViewCookieRefusal.TOO_MANY_PAIRS)
    val counts = pairs.groupingBy { it.first }.eachCount()
    val usable = mutableListOf<Pair<String, String>>()
    val refused = mutableListOf<Pair<String, WebViewCookieRefusal>>()
    pairs.distinctBy { it.first }.forEach { (name, value) ->
        when {
            counts.getValue(name) > 1 -> refused += name to WebViewCookieRefusal.AMBIGUOUS
            !isPlainCookieName(name) || !isPlainCookieValue(value) -> refused += name to WebViewCookieRefusal.UNSAFE_TEXT
            else -> usable += name to value
        }
    }
    return WebViewCookieHeader.Read(usable, refused)
}

private fun isPlainCookieName(name: String): Boolean =
    name.length <= MAX_WEBVIEW_COOKIE_NAME_CHARS && name.none { it <= ' ' || it == ';' || it == '=' || it == ',' || it == '\u007f' }

private fun isPlainCookieValue(value: String): Boolean = value.length <= MAX_WEBVIEW_COOKIE_VALUE_CHARS && isPlainCookieText(value)

sealed interface WebViewCookieOut {
    data class Accepted(val cookie: WebViewSetCookie) : WebViewCookieOut
    data class Refused(val name: String, val reason: WebViewCookieRefusal) : WebViewCookieOut
}

sealed interface WebViewCookieImport {
    /** The header as a whole was refused (see [WebViewCookieHeader.Refused]). */
    data class HeaderRefused(val reason: WebViewCookieRefusal) : WebViewCookieImport

    /** [held], the jar's own cookie with every attribute it has, takes [value]; nothing else about it changes. */
    data class Store(val held: StoredCookie, val value: String) : WebViewCookieImport
    data class Refused(val name: String, val reason: WebViewCookieRefusal) : WebViewCookieImport
}

/** The Set-Cookie values that put [stored] (the jar's cookies for a page) into a WebView, at [nowMillis]. */
fun webViewSetCookies(stored: List<StoredCookie>, nowMillis: Long): List<WebViewCookieOut> = stored.map { cookie ->
    when {
        cookie.name.isEmpty() -> WebViewCookieOut.Refused(cookie.name, WebViewCookieRefusal.UNSAFE_TEXT)
        cookie.expiresAtMillis != null && cookie.expiresAtMillis <= nowMillis ->
            WebViewCookieOut.Refused(cookie.name, WebViewCookieRefusal.EXPIRED)
        else -> {
            val leftSeconds = cookie.expiresAtMillis?.let { (it - nowMillis) / 1000 }
            if (leftSeconds != null && leftSeconds <= 0L) {
                WebViewCookieOut.Refused(cookie.name, WebViewCookieRefusal.EXPIRED)
            } else {
                val sameSite = cookie.extensions.entries.firstOrNull { it.key.equals("SameSite", ignoreCase = true) }?.value
                webViewSetCookieLine(cookie.name, cookie.value) {
                    text("Path", cookie.path)
                    if (!cookie.hostOnly) text("Domain", cookie.domain)
                    if (leftSeconds != null) text("Max-Age", leftSeconds.toString())
                    if (cookie.secure) flag("Secure")
                    if (cookie.httpOnly) flag("HttpOnly")
                    // An unplain SameSite is left out, not the cookie: leaving it out never widens what the cookie reaches.
                    if (sameSite != null && isPlainCookieText(sameSite)) text("SameSite", sameSite)
                }?.let { WebViewCookieOut.Accepted(WebViewSetCookie(it)) }
                    ?: WebViewCookieOut.Refused(cookie.name, WebViewCookieRefusal.UNSAFE_TEXT)
            }
        }
    }
}

/**
 * What to store from a WebView's `name=value` [header] for the page at [pageUrl], given the jar's cookies for that page
 * ([known], as [com.valoser.futacha.shared.network.PersistentCookieStorage.cookiesFor] gives them).
 */
fun webViewCookiesToStore(pageUrl: String, header: String?, known: List<StoredCookie>): List<WebViewCookieImport> {
    if (runCatching { Url(pageUrl) }.isFailure) return emptyList()
    val read = when (val parsed = readWebViewCookieHeader(header)) {
        is WebViewCookieHeader.Refused -> return listOf(WebViewCookieImport.HeaderRefused(parsed.reason))
        is WebViewCookieHeader.Read -> parsed
    }
    return read.refused.map { (name, reason) -> WebViewCookieImport.Refused(name, reason) } +
        read.usable.map { (name, value) ->
            val same = known.filter { it.name == name }
            when {
                same.size > 1 -> WebViewCookieImport.Refused(name, WebViewCookieRefusal.AMBIGUOUS)
                same.isEmpty() -> WebViewCookieImport.Refused(name, WebViewCookieRefusal.UNKNOWN_SCOPE)
                else -> WebViewCookieImport.Store(same.single(), value)
            }
        }
}

/**
 * A WebView Set-Cookie line from [name], [value] and the attributes [build] adds, or null when any text would carry a
 * `;`, a `,` or a control character. Every text goes through here, so none can add attributes of its own: a quoted Path
 * `/x;Domain=…;Max-Age=…` made a host-only session cookie a domain-wide lasting one.
 */
private fun webViewSetCookieLine(name: String, value: String, build: CookieLineAttributes.() -> Unit): String? {
    val attributes = CookieLineAttributes().apply(build)
    if (!attributes.plain || !isPlainCookieText(name) || !isPlainCookieText(value)) return null
    return "$name=$value" + attributes.line
}

private class CookieLineAttributes {
    var plain = true
        private set
    private val text = StringBuilder()
    val line: String get() = text.toString()

    fun text(name: String, value: String) {
        if (!isPlainCookieText(value)) plain = false
        text.append("; ").append(name).append('=').append(value)
    }

    fun flag(name: String) {
        text.append("; ").append(name)
    }
}

private fun isPlainCookieText(text: String): Boolean = text.none { it == ';' || it == ',' || it < ' ' || it == '\u007f' }

/**
 * The usable `name=value` pairs of a Cookie header (see [readWebViewCookieHeader]): a name that appears twice, a part that
 * is not plain, and a header too large or with too many pairs give nothing.
 */
fun webViewCookiePairs(header: String?): List<Pair<String, String>> =
    (readWebViewCookieHeader(header) as? WebViewCookieHeader.Read)?.usable.orEmpty()
