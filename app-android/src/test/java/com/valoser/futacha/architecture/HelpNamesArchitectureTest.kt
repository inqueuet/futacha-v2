package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A name the help puts in 「」 or heads an explanation with is a name the app shows. A menu or a setting that is renamed or taken away leaves the help
 * telling people to press something that is not there, and nothing else notices: the help named 13 such items.
 * Words that are no name on a screen of this app are listed in [NOT_ON_A_SCREEN] with the reason.
 */
class HelpNamesArchitectureTest {
    private fun isHelp(name: String) = name in HELP_FILES
    /** The change log keeps the names of its time, and proves nothing about the screens of today. */
    private fun isAScreenSource(name: String) = !isHelp(name) && name != "ToshiakiReferenceInfoData"

    private fun String.withoutComments() = lineSequence()
        .filterNot { line -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }.joinToString("\n")

    internal fun quotedNames(text: String): List<String> = Regex("「([^「」]+)」").findAll(text.withoutComments())
        .flatMap { match -> match.groupValues[1].split(" → ", "→") }
        .map { it.trim() }.filter { it.isNotEmpty() && '$' !in it && '{' !in it && '"' !in it }.distinct().toList()

    /** The headings of the illustrated help, each step of "A → B" on its own. */
    internal fun headings(text: String): List<String> = Regex("<p class=\"title\">([^<$]+)</p>").findAll(text)
        .flatMap { it.groupValues[1].split(" → ") }.distinct().toList()

    /** The names of the help's own sections, which its texts point to. */
    private val sections: Set<String> by lazy {
        val help = ProductionCode.files.filter { isHelp(it.name) }.joinToString("\n") { it.text }
        (Regex("""renderCurrentHelpSection\("[^"]+", "([^"]+)"""").findAll(help) + Regex("""class=\\?"index\\?">([^<$]+)</label>""").findAll(help))
            .map { it.groupValues[1] }.toSet()
    }

    private val screens: String by lazy {
        val code = ProductionCode.files.filter { isAScreenSource(it.name) }.joinToString("\n") { it.text.withoutComments() }
        val watch = listOf("app-wear/src/main/res/values/strings.xml", "../app-wear/src/main/res/values/strings.xml").map(::File).first { it.isFile }
        code + watch.readText()
    }

    @Test fun everyNameTheHelpQuotesIsOnAScreen() {
        val help = ProductionCode.files.filter { isHelp(it.name) }
        assertEquals(HELP_FILES, help.map { it.name }.toSet())
        val names = help.flatMap { file -> (quotedNames(file.text) + headings(file.text)).distinct().map { file.name to it } }
        assertTrue("only ${names.size} names were looked at", names.size > 200)
        assertEquals(emptyList<String>(), names.filter { (_, name) -> name !in screens && name !in sections && name !in NOT_ON_A_SCREEN }.map { (file, name) -> "$file: $name" })
    }

    @Test fun everyExceptionIsStillQuotedAndStillNotOnAScreen() {
        val quoted = ProductionCode.files.filter { isHelp(it.name) }.flatMap { quotedNames(it.text) + headings(it.text) }.toSet()
        assertEquals(emptySet<String>(), NOT_ON_A_SCREEN.keys.filter { it !in quoted || it in screens }.toSet())
    }

    private companion object {
        val HELP_FILES = setOf(
            "CurrentUsageHelp", "WatcherHelp", "ThumbnailHelp", "AiHelp", "MediaHelp", "ModeOperationGuide",
            "SettingsHelp", "ToshiakiReferenceHelpData", "SettingsUsageGuides"
        )
        val NOT_ON_A_SCREEN: Map<String, String> = (
            // What the finger does, and where: headings that explain a gesture.
            listOf("ロングタッチ", "シングルタッチ", "画像のロングタッチ", "引用文のタッチ", "外部リンクのタッチ", "ファイル名のタッチ",
                "メール欄のタッチ", "レスヘッダーのタッチ", "レスヘッダーのロングタッチ", "レス本文のロングタッチ", "ダブルタップしたままスワイプ",
                "ピンチ操作", "左右にスワイプ", "下に大きくスワイプ", "右にスワイプ").associateWith { "a gesture" } +
                // Headings that name a subject, not something to press.
                listOf("レスヘッダーの番号", "カラーパレット", "Google Lens・Google画像検索", "表示順と操作", "結果の種類", "スケジュール", "概要",
                    "画像が薄くなったり白っぽい", "新着レスが直ぐに取得できない").associateWith { "a subject" } +
                mapOf("すけべしまる" to "an example of what is typed", "ｽｹﾍﾞｼﾏﾙ" to "the same after the change", "n/N" to "how two counts are shown",
                    "総合" to "a page of あいもげ's site")
            )
    }
}
