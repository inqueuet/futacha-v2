package com.valoser.futacha.shared.network.http

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 10-9 (replaces KtorClientUseDoesNotGrowTest): Ktor is gone. No Kotlin/Java source of any module uses an io.ktor
 * package, and no build file, version catalog or R8 rule names a Ktor artifact. The copied ktor-http subset lives in
 * com.valoser.futacha.shared.network.web; Ktor exception names may still appear inside string literals (log samples).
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
}
