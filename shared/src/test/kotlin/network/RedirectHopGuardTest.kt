package com.valoser.futacha.shared.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RedirectHopGuardTest {
    private val from = "https://may.2chan.net/b/futaba.php"

    @Test fun ordinaryFutabaHopsAreAllowed() {
        listOf(
            "/b/res/1.htm",
            "res/1.htm",
            "https://may.2chan.net/b/res/1.htm",
            "https://img.2chan.net/b/src/1.jpg",
            "//dec.2chan.net/up/src/f1.jpg",
            "https://other.example/x?a=%20b"
        ).forEach { assertFalse(shouldRefuseRedirectHop(from, it), it) }
    }

    @Test fun ambiguousHopsAreRefused() {
        listOf(
            "https://user@evil.example/x",
            "https://user:pw@may.2chan.net/b/res/1.htm",
            "https://evil.com%40may.2chan.net/b/res/1.htm",
            "https://evil.com\\@may.2chan.net/b/res/1.htm",
            "https://may．2chan.net/b/res/1.htm",
            "https://mаy.2chan.net/b/res/1.htm" // Cyrillic a
        ).forEach { assertTrue(shouldRefuseRedirectHop(from, it), it) }
    }

    @Test fun relativeLocationResolvesAgainstTheAnsweringUrl() {
        assertFalse(shouldRefuseRedirectHop("https://may.2chan.net/b/res/1.htm", "../futaba.htm"))
        assertTrue(shouldRefuseRedirectHop("https://may.2chan.net/b/res/1.htm", "/b\\@evil/x"))
    }
}
