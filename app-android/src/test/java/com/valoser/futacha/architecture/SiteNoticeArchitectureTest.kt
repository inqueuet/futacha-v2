package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The sentences the site puts on a deleted or isolated post are written once, in `model/ThreadDeletion.kt`. Five lists of
 * them were written by hand, each without another one: a deleted post was read aloud in one mode, and its notice was
 * offered for a quote in another.
 */
class SiteNoticeArchitectureTest {
    private val sentence = Regex("""(?:によって(?:削除|隔離)|(?:立てた|した)人\)?によって)""")
    private fun written(code: String) = code.lines().map { it.substringBefore("//").trim() }
        .filter { !it.startsWith("*") && !it.startsWith("/*") && '"' in it && sentence.containsMatchIn(it) }

    @Test fun theSentencesOfTheSiteAreWrittenInOnePlace() {
        val places = ProductionCode.files.filter { written(it.text).isNotEmpty() }.map { it.nameWithExtension }
        assertEquals(listOf("ThreadDeletion.kt"), places)
    }

    @Test fun theCheckFindsTheEarlierLists() {
        assertEquals(1, written("    \"管理人によって削除\",").size)
        assertEquals(1, written("value.startsWith(\"管理者によって削除\") ||").size)
        assertEquals(1, written("pattern = \"(?:スレッドを立てた人|管理者)によって削除されました\"").size)
        assertEquals(0, written("// 管理者によって削除されました\n * 「書き込みをした人によって削除されました」").size)
    }
}
