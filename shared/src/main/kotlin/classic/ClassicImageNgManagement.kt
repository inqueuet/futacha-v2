package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.normalizeCompatSearchText

enum class ClassicImageNgSource {
    CATALOG,
    THREAD
}

fun classicImageNgKinds(source: ClassicImageNgSource): Set<ClassicNgKind> = when (source) {
    ClassicImageNgSource.CATALOG -> setOf(
        ClassicNgKind.CATALOG_IMAGE,
        ClassicNgKind.CATALOG_IMAGE_PHASH
    )
    ClassicImageNgSource.THREAD -> setOf(
        ClassicNgKind.THREAD_IMAGE,
        ClassicNgKind.THREAD_IMAGE_PHASH
    )
}

/**
 * reference app keeps one ImageNg table per source (catalog/thread), includes the
 * current board plus all-board rows, and orders registrations newest first.
 * Futacha historically split URL and pHash rows into separate kinds, so both
 * kinds must be surfaced by the single reference-compatible manager.
 */
fun classicImageNgManagementRules(
    rules: List<ClassicNgRule>,
    boardKey: String,
    source: ClassicImageNgSource,
    legacyThreadKey: String? = null
): List<ClassicNgRule> = rules.asSequence()
    .filter { rule ->
        rule.kind in classicImageNgKinds(source) &&
            (
                rule.scopeKey == boardKey ||
                    rule.scopeKey == "*" ||
                    (source == ClassicImageNgSource.THREAD && rule.scopeKey == legacyThreadKey)
            )
    }
    .sortedByDescending(ClassicNgRule::createdAtEpochMillis)
    .toList()

fun classicImageNgFirstUrl(rule: ClassicNgRule): String =
    rule.imageUrl?.takeIf(String::isNotBlank)
        ?: rule.normalizedValue.takeIf {
            it.startsWith("https://", ignoreCase = true) ||
                it.startsWith("http://", ignoreCase = true)
        }.orEmpty()

fun classicImageNgDisplayTitle(rule: ClassicNgRule): String =
    rule.memo.takeIf(String::isNotBlank)
        ?: classicImageNgFirstUrl(rule)
            .substringAfterLast('/')
            .substringBefore('?')
            .takeIf(String::isNotBlank)
        ?: "NG画像"

fun classicImageNgMatchesSearch(rule: ClassicNgRule, query: String): Boolean {
    val normalizedQuery = normalizeCompatSearchText(query)
    if (normalizedQuery.isBlank()) return true
    return normalizeCompatSearchText(classicImageNgDisplayTitle(rule)).contains(normalizedQuery) ||
        normalizeCompatSearchText(classicImageNgFirstUrl(rule)).contains(normalizedQuery)
}

fun classicImageNgBoardLabel(rule: ClassicNgRule, currentBoardName: String): String =
    if (rule.scopeKey == "*") "全ての板" else currentBoardName.ifBlank { rule.scopeKey }
