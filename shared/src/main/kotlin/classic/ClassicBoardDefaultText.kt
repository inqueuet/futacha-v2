package com.valoser.futacha.shared.classic

private const val CLASSIC_DEFAULT_TEXT_MIN_SAMPLE_SIZE = 20

data class ClassicBoardDefaultText(
    val defaultSubject: String = "無題",
    val defaultName: String = "名無し"
)

fun classicBoardDefaultSubjectPreferenceKey(boardKey: String): String =
    "compat.board_default.$boardKey.subject"

fun classicBoardDefaultNamePreferenceKey(boardKey: String): String =
    "compat.board_default.$boardKey.name"

/** Every per-board learned-default key, for moving them when a board key is corrected. */
fun classicBoardDefaultPreferenceKeys(boardKey: String): List<String> = listOf(
    classicBoardDefaultSubjectPreferenceKey(boardKey),
    classicBoardDefaultNamePreferenceKey(boardKey)
)

/**
 * Every setting kept under a board's key, in the same order for any key: what a repair of the key moves to the corrected
 * one. The catalog's "そ順"/"監視" (2026-10-13) is one of them (audit L38: it was left behind under the old key).
 */
fun classicBoardScopedPreferenceKeys(boardKey: String): List<String> =
    classicBoardDefaultPreferenceKeys(boardKey) + classicCatalogExtraModePreferenceKey(boardKey)

fun normalizeCompatBoardDefaultText(raw: String?): String =
    raw.orEmpty().replace(Regex("<[^>]*>"), "").trim { it.isWhitespace() || it == '　' }

private fun classicMajorityOrNull(values: List<String>): String? {
    if (values.size < CLASSIC_DEFAULT_TEXT_MIN_SAMPLE_SIZE) return null
    val winner = values.asSequence()
        .filter(String::isNotEmpty)
        .groupingBy { it }
        .eachCount()
        .maxByOrNull(Map.Entry<String, Int>::value)
        ?: return null
    return winner.key.takeIf { winner.value * 2 > values.size }
}

/** Mirrors reference app BoardDefaultTextLearning (20 samples, strict majority). */
fun learnCompatBoardDefaultText(
    current: ClassicBoardDefaultText,
    posts: List<ClassicPostSnapshot>
): ClassicBoardDefaultText = ClassicBoardDefaultText(
    defaultSubject = classicMajorityOrNull(posts.map { normalizeCompatBoardDefaultText(it.subject) })
        ?: current.defaultSubject,
    defaultName = classicMajorityOrNull(posts.map { normalizeCompatBoardDefaultText(it.author) })
        ?: current.defaultName
)

fun shouldHideCompatDefaultSubject(value: String?, learned: ClassicBoardDefaultText): Boolean {
    val normalized = normalizeCompatBoardDefaultText(value)
    return normalized.isNotEmpty() && normalized in setOf(
        normalizeCompatBoardDefaultText(learned.defaultSubject),
        "無念",
        "無題"
    )
}

fun shouldHideCompatDefaultName(value: String?, learned: ClassicBoardDefaultText): Boolean {
    val normalized = normalizeCompatBoardDefaultText(value)
    return normalized.isNotEmpty() && normalized in setOf(
        normalizeCompatBoardDefaultText(learned.defaultName),
        "としあき",
        "名無しさん",
        "名無し"
    )
}
