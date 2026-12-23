package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A stored edit's transform (`{ stored -> ... }`) runs before its value is written, so a notice it shows tells the person
 * of a change that may never be stored: ftutter said 「abc を追加しました」 and 「非表示にしました」, then the write failed (only
 * the log heard of it) and the change was gone on the next read. A transform shows no notice. What it wants to say
 * is kept in a local and shown once the write answered that it wrote (`editPreferenceAnswering`).
 *
 * Allowed by its form: a refusal notice in a block that ends in `null` (the transform writes nothing then, so what it says
 * is already true).
 */
class NoticeAfterTheWriteArchitectureTest {
    private val notice = Regex("""(?<![\w.])(notice\s*=(?!=)|onNotice\s*\(|showMessage\s*\(|showSnackbar\s*\(|onSaved\s*\()""")

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return i + 1 } }
        }
        return text.length
    }

    /**
     * Whether the notice at [at] in [body] (a transform, whose own braces are at 0 and the end) is a refusal: some block
     * around it, inside the transform, ends in `null` (the transform writes nothing then).
     */
    private fun isRefusal(body: String, at: Int): Boolean {
        var depth = 0
        var i = at
        while (i > 0) {
            i--
            when (body[i]) {
                '}' -> depth++
                '{' -> if (depth > 0) depth-- else {
                    if (i == 0) return false
                    val inner = body.substring(i + 1, closing(body, i) - 1).trimEnd()
                    if (Regex("""(^|[\s;{])(return@\w+\s+)?null$""").containsMatchIn(inner)) return true
                }
            }
        }
        return false
    }

    private fun found(name: String, code: String): List<String> =
        Regex("""\{\s*stored\s*->""").findAll(code).flatMap { transform ->
            val open = transform.range.first
            val body = code.substring(open, closing(code, open))
            notice.findAll(body).filterNot { isRefusal(body, it.range.first) }
                .map { "$name:${code.substring(0, open + it.range.first).count { c -> c == '\n' } + 1} ${it.value.trim()}" }
        }.toList()

    @Test fun noStoredEditShowsANoticeBeforeItsWrite() {
        val all = ProductionCode.files.filter { it.extension == "kt" }.flatMap { found(it.name, blankCommentsAndStrings(it.text)) }
        assertEquals("notices inside a stored edit's transform: show them once the write answered", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        fun check(text: String) = found("X", blankCommentsAndStrings(text)).map { it.substringAfter(' ') }
        // The ftutter hide as it was.
        assertEquals(listOf("onNotice("), check("""
            editPreference(FtutterKeys.HIDDEN_THREADS) { stored ->
                val read = readFtutterHiddenThreads(stored)
                onNotice(ftutterHiddenNotice(dropped))
                StoredRewrite.from(read, encodeFtutterList(next))
            }
        """))
        // The NG add as it was: the refusal is allowed, the added notice is not.
        assertEquals(listOf("notice ="), check("""
            editPreference(FtutterKeys.NG_LIST) { stored ->
                when {
                    problem != null -> { notice = problem; null }
                    else -> {
                        (savedNotice ?: ftutterNgAddedNotice(before, after))?.let { notice = it }
                        StoredRewrite.from(read, encodeFtutterNgListForStore(after))
                    }
                }
            }
        """))
        // A refusal that returns from the transform, as the draft does.
        assertEquals(emptyList<String>(), check("""
            editPreferenceNow(key) { stored ->
                if (update.refused) {
                    ftutterDraftsNotice(update)?.let { notice = it }
                    return@editPreferenceNow null
                }
                rewrite
            }
        """))
        assertEquals(emptyList<String>(), check("""
            var saved: String? = null
            editPreferenceAnswering(key, { stored -> saved = "x"; rewrite }) { answer -> if (answer == Written) notice = saved }
        """))
    }

}
