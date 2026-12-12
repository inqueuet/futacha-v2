package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFailsWith
import com.valoser.futacha.shared.media.transport.createAndroidImageTransport

/** S4-1: the Android image client refuses ambiguous URLs like the general clients. */
class AndroidImageTransportUrlGuardTest {
    @Test
    fun imageClientRefusesUserInfoAndEscapedHostsBeforeSending() = runBlocking {
        val transport = createAndroidImageTransport(memoryCookies(), createRootOkHttpClient())
        try {
            listOf(
                "https://evil.com@may.2chan.net/b/src/1.jpg",
                "https://may.2chan.net@evil.com/b/src/1.jpg",
                "https://evil.com%40may.2chan.net/b/src/1.jpg"
            ).forEach { url ->
                assertFailsWith<AmbiguousRequestUrlException>(url) {
                    transport.http.execute(HttpRequestSpec(HttpMethodName.GET, url)) { }
                }
            }
        } finally {
            transport.close()
        }
    }
}
