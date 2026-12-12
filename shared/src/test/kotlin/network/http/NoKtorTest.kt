package com.valoser.futacha.shared.network.http

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 10-9 (replaces KtorClientUseDoesNotGrowTest): Ktor is gone. No Kotlin/Java source of any module uses an io.ktor
 * package, and no build file, version catalog or R8 rule names a Ktor artifact. The copied ktor-http subset lives in
 * com.valoser.futacha.shared.network.web until 11-D1b/c (Phase 14), which deleted it: what the app still needs of it is
 * its own small code in network/url, network/cookie and network/http. Ktor exception names may still appear inside
 * string literals (log samples).
 */
class NoKtorTest {
    private val repo: File = listOf(File(".."), File(".")).map { it.canonicalFile }.first { File(it, "settings.gradle.kts").isFile }
    private val modules = listOf("shared", "app-android", "app-wear", "core-wearable")
    private val code = Regex("""^\s*import\s+io\.ktor\.|(?<!["\w])io\.ktor\.(?![^"]*")""")

    private fun files(filter: (File) -> Boolean): List<File> = modules.map { File(repo, it) }.filter(File::isDirectory)
        .flatMap { m -> m.walkTopDown().onEnter { it.name != "build" && it.name != ".gradle" }.filter { it.isFile && filter(it) }.toList() }

    @Test fun noSourceUsesKtor() {
        val hits = files { it.extension == "kt" || it.extension == "java" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> l.trimStart().let { t -> !t.startsWith("*") && !t.startsWith("/*") && !t.startsWith("//") } && code.containsMatchIn(l) }
                .map { (i, l) -> "${f.relativeTo(repo)}:${i + 1}: ${l.trim()}" }
        }
        assertTrue(hits.isEmpty(), "io.ktor in code:\n" + hits.joinToString("\n"))
    }

    @Test fun noBuildFileCatalogOrR8RuleNamesKtor() {
        val build = files { it.name.endsWith(".gradle.kts") || it.extension == "pro" } +
            listOf(File(repo, "gradle/libs.versions.toml"), File(repo, "build.gradle.kts"), File(repo, "settings.gradle.kts")).filter(File::isFile)
        val hits = build.filter { f -> f.readLines().any { l -> !l.trimStart().startsWith("#") && !l.trimStart().startsWith("//") && "ktor" in l.lowercase() } }
        assertTrue(hits.isEmpty(), "Ktor named in: " + hits.joinToString { it.relativeTo(repo).path })
    }

    /** 11-D1b/c: the copy of ktor-http is gone and no code refers to its package again. */
    @Test fun theKtorCopyIsGone() {
        assertTrue(!File(repo, "shared/src/main/kotlin/network/web").exists(), "network/web came back")
        val copyPackage = Regex("""\bcom\.valoser\.futacha\.shared\.network\.web\b""")
        val hits = files { it.extension == "kt" || it.extension == "java" }.filter { f ->
            f.readLines().any { l -> l.trimStart().let { t -> !t.startsWith("*") && !t.startsWith("/*") && !t.startsWith("//") } && copyPackage.containsMatchIn(l) }
        }
        assertTrue(hits.isEmpty(), "network.web used in: " + hits.joinToString { it.relativeTo(repo).path })
    }
}
