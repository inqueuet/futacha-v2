package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse

data class ClassicPostActionCandidate(val label: String, val value: String)

/** Exact 3x3 labels from ThreadContextDialogFragment in reference app. */
fun classicReferencePostContextLabels(): List<List<String>> = listOf(
    listOf("web", "抽出", "NG登録"),
    listOf("del", "削除", "そうだね"),
    listOf("クイック", "返信", "コピー")
)

fun classicPostActionCandidates(post: ClassicPostSnapshot): List<ClassicPostActionCandidate> = buildList {
    add(ClassicPostActionCandidate("No", "No.${post.postNo}"))
    // The legacy reference app exposes ID and IP as separate choices.  A snapshot may carry
    // either value in the timestamp, posterId, or both, so inspect all visible
    // header identities instead of assuming posterId is the complete header.
    classicPosterIdentities(post).forEach { identity ->
        add(ClassicPostActionCandidate(identity.kind.name, identity.display))
    }
    // Offer the original attachment; thumbnail aliases are only for resolving existing quotes.
    classicPostMediaFileNames(post, includeThumbnail = false).forEach { fileName ->
        add(ClassicPostActionCandidate("file", fileName))
    }
    post.mail?.takeIf(String::isNotBlank)?.let { add(ClassicPostActionCandidate("mail", it)) }
    classicSelectablePostBodyLines(post).forEach {
        add(ClassicPostActionCandidate("本文", it))
    }
}

/** Lines shown by the old reference app's quote/quick-reply dialogs. */
fun classicSelectablePostBodyLines(post: ClassicPostSnapshot): List<String> =
    postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText().lineSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .filterNot(::isCompatSystemPostLine)
        .toList()

private fun isCompatSystemPostLine(line: String): Boolean {
    val value = line.trim()
    return value.startsWith("このスレッドは", ignoreCase = false) ||
        value.startsWith("IP:", ignoreCase = true) ||
        value.startsWith("削除依頼") ||
        com.valoser.futacha.shared.model.isSiteNoticeLine(value) ||
        value.startsWith("削除されました") ||
        value.startsWith("隔離されました") ||
        value.startsWith("キタ") ||
        value.startsWith("残り時間") ||
        value.startsWith("消えます")
}

/** 引用の行（「>」「＞」で始まる）。 */
fun isCompatQuotedLine(line: String): Boolean = line.trimStart().let { it.startsWith(">") || it.startsWith("＞") }

/**
 * 「レス相手選択」：本文のうち、相手が自分で書いた行（引用の行でないもの）だけを選ぶ（may 1447448981：
 * 長い引用を含むレスに返す時、全選択・全解除のどちらからでも手間だった）。
 */
fun classicOwnWordsSelection(candidates: List<ClassicPostActionCandidate>): Set<Int> =
    candidates.indices.filter { candidates[it].label == "本文" && !isCompatQuotedLine(candidates[it].value) }.toSet()

fun classicQuoteSelection(candidates: List<ClassicPostActionCandidate>, selectedIndices: Set<Int>): String {
    val quoted = candidates.mapIndexedNotNull { index, candidate -> candidate.value.takeIf { index in selectedIndices } }
        .joinToString("\n") { line -> line.lineSequence().joinToString("\n") { ">$it" } }
    // Leave the caret on a fresh reply line, matching the legacy reply form.
    return quoted.takeIf(String::isNotBlank)?.plus("\n").orEmpty()
}

/**
 * Where text that opens the reply screen goes. An unsent writing is taken away only by the person's own choice: "上書き" in
 * the selection dialog replaces the body, and the quick quote's 「消して引用だけにする」 (asked, or fixed in the settings)
 * starts a new writing, with neither the title nor the picture meant for another reply. Everything else goes after it.
 * Before, the quick quote replaced the body unasked and left the picture.
 */
enum class ClassicOpeningTextPlacement { AFTER_UNSENT_TEXT, REPLACING_BY_THE_PERSONS_CHOICE, NEW_WRITING_BY_THE_PERSONS_CHOICE }

/** The draft the reply screen opens with: [old] (null: none) with [text] placed as [placement] says; the other fields stay, but for a new writing's title and picture. */
fun classicDraftWithOpeningText(
    old: ClassicReplyDraft?,
    tabKey: String,
    text: String,
    placement: ClassicOpeningTextPlacement,
    nowMillis: Long
): ClassicReplyDraft {
    val comment = when (placement) {
        ClassicOpeningTextPlacement.REPLACING_BY_THE_PERSONS_CHOICE, ClassicOpeningTextPlacement.NEW_WRITING_BY_THE_PERSONS_CHOICE -> text
        ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT ->
            if (old?.comment?.isNotBlank() == true) old.comment + "\n" + text else text
    }
    val kept = if (placement == ClassicOpeningTextPlacement.NEW_WRITING_BY_THE_PERSONS_CHOICE) old?.copy(subject = "", attachmentUri = null, attachmentIsHandwriting = false) else old
    return kept?.copy(comment = comment, updatedAtEpochMillis = nowMillis)
        ?: ClassicReplyDraft(tabKey = tabKey, comment = comment, updatedAtEpochMillis = nowMillis)
}

fun classicQuickQuoteText(post: ClassicPostSnapshot): String {
    val lines = classicSelectablePostBodyLines(post)
    // Start the reply immediately on the next line.
    return if (lines.isEmpty()) {
        ">No.${post.postNo}\n"
    } else {
        lines.joinToString("\n", postfix = "\n") { ">$it" }
    }
}

fun classicGoogleSearchTerms(post: ClassicPostSnapshot): List<String> =
    // This deliberately follows ThreadWebSearchDialogFragment's broad token
    // matcher instead of splitting every word at punctuation.
    Regex("[0-9ァ-ヶa-zA-Z一-龠\\-ー \\u3000]+")
        .eachMatch(postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText())
        .map { it.value.trim() }
        .filter(String::isNotBlank)
        .distinct()
        .take(100)
        .toList()
