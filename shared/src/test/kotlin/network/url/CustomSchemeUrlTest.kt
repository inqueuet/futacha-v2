package com.valoser.futacha.shared.network.url

import kotlin.test.Test
import kotlin.test.assertEquals

/** 10-9: a scheme with '.', '-', '+' or digits parses as on Ktor (the あいもげ approval return uses one). */
class CustomSchemeUrlTest {
    @Test fun aDottedSchemeParsesWithItsQuery() {
        for (scheme in listOf("com.valoser.futacha", "futacha-aimoge", "a+b1")) {
            val url = Url("$scheme://auth/callback?state=abc&code=def")
            assertEquals(scheme, url.protocol.name)
            assertEquals("auth", url.host)
            assertEquals("abc", url.parameters["state"])
            assertEquals("def", url.parameters["code"])
        }
    }
}
