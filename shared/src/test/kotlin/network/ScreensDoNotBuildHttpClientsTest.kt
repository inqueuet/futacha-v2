package com.valoser.futacha.shared.network

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Screens never build or close an HTTP client: the clients live in network/ (9-6). */
class ScreensDoNotBuildHttpClientsTest {
    @Test fun uiSourcesDoNotCreateHttpClients() {
        val root = listOf(File("src/main/kotlin/ui"), File("shared/src/main/kotlin/ui")).first { it.isDirectory }
        val forbidden = listOf("createAimogeHttpClient", "createHttpClient(", "HttpClient(")
        val hits = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> forbidden.any { it in line } }
                .map { (i, line) -> "${file.path}:${i + 1}: ${line.trim()}" }
        }.toList()
        assertTrue(hits.isEmpty(), "HTTP clients built in ui/:\n" + hits.joinToString("\n"))
    }
}
