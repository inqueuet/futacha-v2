package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A bound service's connection is released when it can never connect: Android says a binding that died and a null
 * binding are unbound by the app, and a bind that returned false still holds the connection until it is unbound. The
 * on-device AI session only forgot the messenger: the next request reused the dead connection and waited out its whole
 * timeout, and the :ai process stayed bound.
 *
 * So every `ServiceConnection` overrides `onBindingDied` and `onNullBinding`, each unbinding (`unbindNow` or
 * `unbindService`), and every file that calls `bindService` unbinds where its result is false.
 */
class ServiceConnectionArchitectureTest {
    @Test fun aConnectionThatCanNeverConnectIsUnbound() {
        val connections = ProductionCode.files.count { "ServiceConnection {" in blankCommentsAndStrings(it.text) }
        assertTrue("the connections were found: $connections", connections >= 1)
        val open = ProductionCode.files.flatMap { file -> unreleased(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("connections kept when they can never connect", emptyList<String>(), open)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            class Session {
                private fun bind(appContext: Context) {
                    scope.launch {
                        val bound = runCatching { appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                        if (!bound) {
                            mainHandler.post { bindWaiters.bindFailed() }
                        }
                    }
                }
                private fun createConnection() = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) { remote = service }
                    override fun onServiceDisconnected(name: ComponentName?) { clearRemoteConnection() }
                    override fun onBindingDied(name: ComponentName?) {
                        clearRemoteConnection()
                    }
                    override fun onNullBinding(name: ComponentName?) {
                        clearRemoteConnection()
                    }
                }
            }
        """.trimIndent()
        assertEquals(listOf("onBindingDied keeps the connection", "onNullBinding keeps the connection", "a refused bind keeps the connection"), unreleased(earlier))
        val withoutOverrides = """
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
                override fun onServiceDisconnected(name: ComponentName?) {}
            }
        """.trimIndent()
        assertEquals(listOf("onBindingDied is not handled", "onNullBinding is not handled"), unreleased(withoutOverrides))
    }

    private companion object {
        private val UNBIND = Regex("""\b(?:unbindNow|unbindService)\(""")

        fun unreleased(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            val found = mutableListOf<String>()
            Regex("""ServiceConnection\s*\{""").findAll(code).forEach { connection ->
                val body = blockFrom(code, connection.range.last)
                listOf("onBindingDied", "onNullBinding").forEach { callback ->
                    val at = Regex("""override\s+fun\s+$callback\s*\([^)]*\)\s*\{""").find(body)
                    when {
                        at == null -> found += "$callback is not handled"
                        !UNBIND.containsMatchIn(blockFrom(body, at.range.last)) -> found += "$callback keeps the connection"
                    }
                }
            }
            Regex("""\bbindService\(""").findAll(code).forEach { bind ->
                val refused = Regex("""if\s*\(\s*!\s*\w+\s*\)\s*\{""").find(code, bind.range.last)
                    ?.takeIf { it.range.first - bind.range.last < 400 }
                if (refused == null || !UNBIND.containsMatchIn(blockFrom(code, refused.range.last))) {
                    found += "a refused bind keeps the connection"
                }
            }
            return found
        }

        /** The block that opens at the brace at [brace], braces included. */
        private fun blockFrom(code: String, brace: Int): String {
            var depth = 0
            var at = brace
            while (at < code.length) {
                when (code[at]) { '{' -> depth++; '}' -> depth-- }
                if (depth == 0) break
                at++
            }
            return code.substring(brace, (at + 1).coerceAtMost(code.length))
        }
    }
}
