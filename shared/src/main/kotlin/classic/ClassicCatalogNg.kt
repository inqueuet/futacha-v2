package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.text.normalizeCompatCatalogMatchText
import com.valoser.futacha.shared.text.normalizeCompatSearchText

/**
 * Catalog NG matching kept in one place so imported keyword.cfg rules and
 * rules created from the current UI have exactly the same behavior.
 *
 * The old reference app had three independent catalog lists:
 * CatalogExtract (highlight), CatalogIgnore (hide by word), and
 * CatalogRefuse (hide one exact thread). The current app used to collapse the
 * latter two into CATALOG_WORD/CATALOG_THREAD, which made old data appear in
 * the settings but not behave the same way.
 */
fun classicCatalogRulesForBoard(
    rules: List<ClassicNgRule>,
    boardKey: String
): List<ClassicNgRule> = rules.filter { it.scopeKey == boardKey || it.scopeKey == "*" }

/**
 * The first compatibility implementation used CATALOG_THREAD/CATALOG_WORD,
 * while both reference app persist the same concepts as
 * CatalogRefuse/CatalogIgnore.  Keep both aliases visible in the reference
 * management screens so rules created by an older Futacha build never become
 * effective-but-impossible-to-delete entries.
 */
fun classicCatalogManagementKinds(kind: ClassicNgKind): Set<ClassicNgKind> = when (kind) {
    ClassicNgKind.CATALOG_REFUSE -> setOf(ClassicNgKind.CATALOG_REFUSE, ClassicNgKind.CATALOG_THREAD)
    ClassicNgKind.CATALOG_IGNORE -> setOf(ClassicNgKind.CATALOG_IGNORE, ClassicNgKind.CATALOG_WORD)
    else -> setOf(kind)
}

fun classicCatalogManagementRules(
    rules: List<ClassicNgRule>,
    boardKey: String,
    kind: ClassicNgKind
): List<ClassicNgRule> {
    val acceptedKinds = classicCatalogManagementKinds(kind)
    val applicable = rules.filter {
        it.kind in acceptedKinds && (it.scopeKey == boardKey || it.scopeKey == "*")
    }
    return when (kind) {
        // CatalogRefuseDao orders newest registrations first.
        ClassicNgKind.CATALOG_REFUSE -> applicable.sortedByDescending(ClassicNgRule::createdAtEpochMillis)
        // CatalogExtract/CatalogIgnore are ordered by their displayed word.
        ClassicNgKind.CATALOG_EXTRACT,
        ClassicNgKind.CATALOG_IGNORE -> applicable.sortedByPrecomputedKey {
            normalizeCompatSearchText(classicCatalogManagementDisplayValue(it))
        }
        else -> applicable
    }
}

/**
 * 「全て削除」 in a catalog NG manager removes only the rules the dialog listed for this board
 * (and the all-board ones) - never another board's rules of the same kind, which the user never saw
 * (audit2 S17B-01). A listed rule that no longer belongs here is left alone too.
 */
fun classicCatalogBulkDeleteIds(
    listed: List<ClassicNgRule>,
    boardKey: String,
    kind: ClassicNgKind
): List<String> {
    val kinds = classicCatalogManagementKinds(kind)
    return listed
        .filter { it.kind in kinds && (it.scopeKey == boardKey || it.scopeKey == "*") }
        .map(ClassicNgRule::id)
        .distinct()
}

/** User-facing value stored separately from the normalized matching value. */
fun classicCatalogManagementDisplayValue(rule: ClassicNgRule): String = when (rule.kind) {
    ClassicNgKind.CATALOG_EXTRACT,
    ClassicNgKind.CATALOG_IGNORE,
    ClassicNgKind.CATALOG_WORD -> rule.memo.takeIf(String::isNotBlank) ?: rule.normalizedValue
    else -> rule.normalizedValue
}

/** CatalogRefuse rows are exactly the four-character title and URL on two lines. */
fun classicCatalogRefuseDisplayText(rule: ClassicNgRule): String = buildString {
    rule.memo.takeIf(String::isNotBlank)?.let {
        append(it)
        append('\n')
    }
    append(rule.normalizedValue)
}

fun hasCompatCatalogManagementDuplicate(
    rules: List<ClassicNgRule>,
    value: String,
    excludingRuleId: String? = null
): Boolean {
    val normalized = normalizeCompatSearchText(value)
    return normalized.isNotBlank() && rules.any {
        it.id != excludingRuleId && normalizeCompatSearchText(it.normalizedValue) == normalized
    }
}

/** Pre-normalized lookup used by large compatibility catalogs. */
data class ClassicCatalogRuleIndex(
    val hiddenThreadValues: Set<String>,
    val hiddenWords: List<String>,
    val hiddenImageValues: Set<String>,
    val extractWords: List<String>,
    /** 18-20: regular-expression NG and watch words, matched against the title as written. */
    val hiddenRegexes: List<ClassicNgRegexWord> = emptyList(),
    val extractRegexes: List<ClassicNgRegexWord> = emptyList()
) {
    fun hides(item: CatalogItem): Boolean {
        val id = item.id.normalizeCompatCatalogValue()
        val threadUrl = item.threadUrl.normalizeCompatCatalogValue()
        if (id in hiddenThreadValues || threadUrl in hiddenThreadValues) return true
        val rawTitle = item.title.orEmpty()
        val title = rawTitle.normalizeCompatCatalogValue()
        if (hiddenWords.any(title::contains)) return true
        if (hiddenRegexes.any { it.matches(rawTitle) }) return true
        return listOfNotNull(item.fullImageUrl, item.thumbnailUrl)
            .any { it.normalizeCompatCatalogValue() in hiddenImageValues }
    }

    fun extracts(item: CatalogItem): Boolean {
        val rawTitle = item.title.orEmpty()
        val title = rawTitle.normalizeCompatCatalogValue()
        return extractWords.any(title::contains) || extractRegexes.any { it.matches(rawTitle) }
    }
}

fun buildCompatCatalogRuleIndex(rules: List<ClassicNgRule>): ClassicCatalogRuleIndex {
    fun values(vararg kinds: ClassicNgKind): List<String> {
        val accepted = kinds.toSet()
        return rules.asSequence()
            .filter { it.kind in accepted && !it.isRegex }
            .map { it.normalizedValue.normalizeCompatCatalogValue() }
            .filter(String::isNotBlank)
            .distinct()
            .toList()
    }
    return ClassicCatalogRuleIndex(
        hiddenThreadValues = values(ClassicNgKind.CATALOG_THREAD, ClassicNgKind.CATALOG_REFUSE).toSet(),
        hiddenWords = values(ClassicNgKind.CATALOG_WORD, ClassicNgKind.CATALOG_IGNORE),
        hiddenImageValues = values(ClassicNgKind.CATALOG_IMAGE).toSet(),
        extractWords = values(ClassicNgKind.CATALOG_EXTRACT),
        hiddenRegexes = classicNgRegexWords(rules.asSequence().filter {
            it.kind == ClassicNgKind.CATALOG_WORD || it.kind == ClassicNgKind.CATALOG_IGNORE
        }),
        extractRegexes = classicNgRegexWords(rules.asSequence().filter { it.kind == ClassicNgKind.CATALOG_EXTRACT })
    )
}

fun classicCatalogItemMatchesRule(item: CatalogItem, rule: ClassicNgRule): Boolean {
    if (rule.isRegex) {
        return when (rule.kind) {
            ClassicNgKind.CATALOG_WORD,
            ClassicNgKind.CATALOG_IGNORE,
            ClassicNgKind.CATALOG_EXTRACT -> classicNgRegexWordOrNull(rule.normalizedValue)
                ?.matches(item.title.orEmpty()) == true
            else -> false
        }
    }
    val value = normalizeCompatSearchText(rule.normalizedValue)
    if (value.isBlank()) return false
    return when (rule.kind) {
        ClassicNgKind.CATALOG_THREAD,
        ClassicNgKind.CATALOG_REFUSE -> listOf(item.id, item.threadUrl).any {
            it.normalizeCompatCatalogValue() == value
        }

        ClassicNgKind.CATALOG_WORD,
        ClassicNgKind.CATALOG_IGNORE,
        ClassicNgKind.CATALOG_EXTRACT -> item.title.orEmpty()
            .normalizeCompatCatalogValue()
            .contains(value)

        ClassicNgKind.CATALOG_IMAGE -> listOfNotNull(item.fullImageUrl, item.thumbnailUrl).any {
            it.normalizeCompatCatalogValue() == value
        }

        // pHash is resolved asynchronously by the UI and is intentionally not
        // treated as a string rule here.
        ClassicNgKind.CATALOG_IMAGE_PHASH -> false
        else -> false
    }
}

fun classicCatalogItemIsExtracted(
    item: CatalogItem,
    rules: List<ClassicNgRule>
): Boolean = rules.any {
    it.kind == ClassicNgKind.CATALOG_EXTRACT && classicCatalogItemMatchesRule(item, it)
}

/** Returns the original words that actually matched this catalog item. */
fun classicCatalogMatchedWords(
    item: CatalogItem,
    watchWords: List<String>,
    rules: List<ClassicNgRule>
): List<String> {
    if (watchWords.isEmpty() && rules.none { it.kind == ClassicNgKind.CATALOG_EXTRACT }) return emptyList()
    val matches = classicCatalogMatchedWordsUnchecked(item, watchWords, rules)
    return if (matches.isEmpty()) emptyList() else matches
}

private fun classicCatalogMatchedWordsUnchecked(
    item: CatalogItem,
    watchWords: List<String>,
    rules: List<ClassicNgRule>
): List<String> = buildList {
    val title = item.title.orEmpty().normalizeCompatCatalogValue()
    watchWords.map(String::trim).filter(String::isNotBlank).forEach { word ->
        if (title.contains(word.normalizeCompatCatalogValue())) add(word)
    }
    // A regular expression is named by the part of the title it found.
    rules.asSequence()
        .filter { it.kind == ClassicNgKind.CATALOG_EXTRACT && it.isRegex }
        .mapNotNull { rule ->
            // Compiled once per pattern and searched within the time limit (the catalog asks for every cell).
            classicNgRegexWordOrNull(rule.normalizedValue)
                ?.find(item.title.orEmpty())
                ?.let { found -> found.takeIf(String::isNotBlank) ?: rule.normalizedValue }
        }
        .forEach(::add)
    rules.asSequence()
        .filter { it.kind == ClassicNgKind.CATALOG_EXTRACT && !it.isRegex }
        .map { it.normalizedValue.trim() }
        .filter(String::isNotBlank)
        .filter { title.contains(it.normalizeCompatCatalogValue()) }
        .forEach(::add)
}.distinctBy(String::normalizeCompatCatalogValue)

private fun String.normalizeCompatCatalogValue(): String = normalizeCompatCatalogMatchText(this)
