package com.valoser.futacha.shared.repository

/**
 * A WebView cookie store for tests: records each removal, in order, and fails when [failing] is set (as a device without
 * a WebView does). Tests that touch no cookie removal pass [NoWebViewCookies].
 */
class RecordingWebViewCookies(var failing: Boolean = false, var header: String? = null, private val onCall: (String) -> Unit = {}) : WebViewCookies {
    val calls = java.util.concurrent.CopyOnWriteArrayList<String>()

    override suspend fun removeAll() = record("removeAll")

    override suspend fun remove(domain: String, path: String, name: String) = record("remove $domain $path $name")

    override suspend fun requestHeaderFor(url: String): String? {
        record("read $url")
        return header
    }

    private fun record(call: String) {
        onCall(call)
        if (failing) throw IllegalStateException("no WebView")
        calls += call
    }
}

/** For tests that remove no cookie: a removal fails the test, never passes unseen. */
object NoWebViewCookies : WebViewCookies {
    override suspend fun removeAll() = error("this test removes no cookie: give it a RecordingWebViewCookies")

    override suspend fun remove(domain: String, path: String, name: String) =
        error("this test removes no cookie: give it a RecordingWebViewCookies")

    override suspend fun requestHeaderFor(url: String): String? = null
}
