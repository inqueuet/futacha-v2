@file:OptIn(ExperimentalSerializationApi::class)

package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.PostAttachment
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import com.valoser.futacha.shared.site.storeCanonicalThreadOf
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.stableCompatHash
import kotlinx.serialization.ExperimentalSerializationApi

@Serializable
data class ClassicBoard(
    val key: String,
    val name: String,
    val canonicalUrl: String,
    val originalUrl: String,
    val sortOrder: Int
) {
    fun toBoardSummary(): BoardSummary = BoardSummary(
        id = key,
        name = name,
        category = "互換モード",
        url = originalUrl,
        description = canonicalUrl
    )
}

@Serializable
data class ScrollAnchor(
    val postNo: String? = null,
    val offsetPx: Int = 0,
    val fallbackIndex: Int = 0,
    val snapshotRevision: Long = 0L
)

@Serializable
data class ClassicTab(
    val key: String,
    val canonicalUrl: String,
    val originalUrl: String,
    val boardKey: String,
    val boardName: String,
    val threadNo: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val replyCount: Int = 0,
    val checkedReplyCount: Int = 0,
    val isDead: Boolean = false,
    /** ThreadData.FLAGS_DELETED (the normal user-deleted state). */
    val isDeleted: Boolean = false,
    val isIsolated: Boolean = false,
    val isExploded: Boolean = false,
    val isOld: Boolean = false,
    val favorite: Boolean = false,
    val insertedAtEpochMillis: Long,
    val contentUpdatedAtEpochMillis: Long,
    val scrollAnchor: ScrollAnchor = ScrollAnchor(),
    val snapshotRevision: Long = 0L,
    /** Whether opening this catalog item should force one live thread request. */
    val refreshOnActivation: Boolean = false
) {
    val unreadCount: Int get() = (replyCount - checkedReplyCount).coerceAtLeast(0)
}

/** Mirrors the reference toolbar's red update variant for the tab button. */
fun hasCompatTabToolbarUpdate(tabs: List<ClassicTab>): Boolean =
    tabs.any { !it.isDead && it.unreadCount > 0 }

@Serializable
data class ClassicHistoryEntry(
    val canonicalUrl: String,
    val originalUrl: String,
    val boardKey: String,
    val boardName: String,
    val threadNo: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val replyCount: Int = 0,
    val contentUpdatedAtEpochMillis: Long,
    val scrollAnchor: ScrollAnchor = ScrollAnchor(),
    /** Legacy records retain their previous order until the next actual visit. */
    val lastVisitedEpochMillis: Long = contentUpdatedAtEpochMillis
) {
    /** What was worked out from this row's address; no part of the row itself. */
    @kotlinx.serialization.Transient internal val memo = com.valoser.futacha.shared.model.HistoryRowMemo()
}

@Serializable
data class ClassicReplyDraft(
    val tabKey: String,
    val name: String = "",
    val email: String = "",
    val subject: String = "",
    val comment: String = "",
    val attachmentUri: String? = null,
    val attachmentIsHandwriting: Boolean = false,
    val deleteKey: String = "",
    val updatedAtEpochMillis: Long
)

/**
 * Whether the draft holds something the person wrote and has not sent: a subject, a body or a picture. Such a draft is
 * never lost with its tab unless the person closed the tab, and then the closed-tab record keeps it ([ClosedCompatTab]).
 * The name, the mail and the delete key alone do not count: they are filled in from the settings.
 * [UNSENT_REPLY_DRAFT_SQL] is the same rule in SQL; a test keeps the two equal.
 */
val ClassicReplyDraft.holdsUnsentContent: Boolean
    get() = subject.isNotEmpty() || comment.isNotEmpty() || attachmentUri != null

/** [holdsUnsentContent] as a condition on compat_reply_draft's columns. */
const val UNSENT_REPLY_DRAFT_SQL = "(subject<>'' OR comment<>'' OR attachment_uri IS NOT NULL)"

/**
 * PostBuild owns a board-scoped draft rather than a thread-tab draft.
 * Keeping the two records distinct mirrors the target Activity lifetime and
 * prevents opening a reply form from accidentally inheriting a thread build.
 */
@Serializable
data class ClassicBuildDraft(
    val boardKey: String,
    val name: String = "",
    val email: String = "",
    val subject: String = "",
    val comment: String = "",
    val attachmentUri: String? = null,
    val attachmentIsHandwriting: Boolean = false,
    val deleteKey: String = "",
    val updatedAtEpochMillis: Long
)

@Serializable
data class ClassicPostSnapshot(
    val position: Int,
    val postNo: String,
    val author: String? = null,
    val subject: String? = null,
    val mail: String? = null,
    val timestamp: String,
    val posterId: String? = null,
    val messageHtml: String,
    val imageUrl: String? = null,
    val thumbnailUrl: String? = null,
    val saidaneLabel: String? = null,
    val isDeleted: Boolean = false,
    val isIsolated: Boolean = false,
    /** True only for the reference-compatible notice shown while deleted content is hidden. */
    val isContentRedacted: Boolean = false,
    val referencedCount: Int = 0,
    /** Source thumbnail dimensions used to preserve the target's aspect-ratio layout. */
    val thumbnailWidth: Int? = null,
    val thumbnailHeight: Int? = null,
    /** Original file size advertised by the thread page; bounds network thumbnail upgrades. */
    val imageFileSizeBytes: Long? = null,
    /** Non-null only for a synthetic gallery/viewer item from an inline media link. */
    val mediaKey: String? = null,
    /** Retained for modern-mode quote navigation when a compatibility cache is reused. */
    val quoteReferences: List<QuoteReference> = emptyList(),
    val quoteReferencesParsed: Boolean = false,
    /** あいもげ: every file of the post. Never written when empty, so a Futaba copy keeps its bytes. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val attachments: List<PostAttachment> = emptyList(),
    /** あいもげ: the header number ([com.valoser.futacha.shared.model.Post.displayNumber]); never written when null. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val displayNumber: Int? = null
)

@Serializable
data class ClassicThreadSnapshot(
    val tabKey: String,
    val revision: Long,
    val fetchedAtEpochMillis: Long,
    val boardTitle: String? = null,
    val expiresAtLabel: String? = null,
    val deletedNotice: String? = null,
    val posts: List<ClassicPostSnapshot>,
    /** Preserves parser truncation state so a partial server cache cannot replace a fuller local copy. */
    val isTruncated: Boolean = false,
    val truncationReason: String? = null,
    val quoteReferencesComplete: Boolean = true
)

@Serializable
data class ClosedCompatTab(
    val tab: ClassicTab,
    val originalIndex: Int,
    val draft: ClassicReplyDraft? = null,
    val snapshot: ClassicThreadSnapshot? = null,
    /** Plan B6: each mode's mark and order on the tab when it closed, put back by a restore. */
    val views: List<ClassicSharedTabView> = emptyList()
)

@Serializable
data class ClosedTabBatch(
    val id: String,
    val tabs: List<ClosedCompatTab>,
    val selectedTabKey: String?,
    /** Plan B6: the record is kept until then (24 hours). Before B6 this was the 7-second undo deadline. */
    val expiresAtEpochMillis: Long,
    /** Plan B6: the mode that closed the tabs ([ExperienceProfile.persistedValue]), null when not known. */
    val closedBy: String? = null,
    /** Plan B6: the undo notice shows until then (7 seconds); 0 in a record written before B6 ([noticeDeadlineEpochMillis]). */
    val noticeUntilEpochMillis: Long = 0L
)

enum class SelectorPresentation { ABOVE, OVER }

@Serializable
data class ClassicWorkspaceRecord(
    val activeTabKey: String? = null,
    val catalogHostBoardKey: String? = null,
    val mainSelectorOpen: Boolean = false,
    val catalogSelectorOpen: Boolean = false,
    val threadSelectorOpen: Boolean = false,
    val selectorPresentation: SelectorPresentation = SelectorPresentation.ABOVE,
    val generation: Long = 0L
)

enum class ClassicCatalogSort { CATALOG, NEW, OLD, MANY, FEW, LIVELY }

enum class ClassicCatalogLayout { GRID, LIST }

data class ClassicCatalogSnapshot(
    val boardKey: String,
    val sort: ClassicCatalogSort,
    val revision: Long,
    val fetchedAtEpochMillis: Long,
    val items: List<CatalogItem>,
    val itemStates: Map<String, ClassicCatalogItemState> = emptyMap()
)

enum class ClassicCatalogDroppedClass { DIE, ISOLATED, DELETED }

data class ClassicCatalogItemState(
    val createdAtEpochSeconds: Long,
    val isOld: Boolean
)

data class ClassicDroppedCatalogItem(
    val boardKey: String,
    val item: CatalogItem,
    val droppedAtEpochMillis: Long,
    val lastSeenAtEpochMillis: Long = droppedAtEpochMillis,
    val classification: ClassicCatalogDroppedClass = ClassicCatalogDroppedClass.DIE
)

@Serializable
data class ClassicCatalogSnapshotItem(
    val id: String,
    val threadUrl: String,
    val title: String?,
    val thumbnailUrl: String?,
    val fullImageUrl: String?,
    val thumbnailWidth: Int?,
    val thumbnailHeight: Int?,
    val replyCount: Int,
    val expiresAtEpochMillis: Long?,
    val createdAtEpochSeconds: Long = 0L,
    val isOld: Boolean = false
) {
    fun toCatalogItem(): CatalogItem = CatalogItem(
        id = id,
        threadUrl = threadUrl,
        title = title,
        thumbnailUrl = thumbnailUrl,
        fullImageUrl = fullImageUrl,
        thumbnailWidth = thumbnailWidth,
        thumbnailHeight = thumbnailHeight,
        replyCount = replyCount,
        expiresAtEpochMillis = expiresAtEpochMillis
    )

    companion object {
        fun from(
            item: CatalogItem,
            state: ClassicCatalogItemState? = null
        ): ClassicCatalogSnapshotItem = ClassicCatalogSnapshotItem(
            id = item.id,
            threadUrl = item.threadUrl,
            title = item.title,
            thumbnailUrl = item.thumbnailUrl,
            fullImageUrl = item.fullImageUrl,
            thumbnailWidth = item.thumbnailWidth,
            thumbnailHeight = item.thumbnailHeight,
            replyCount = item.replyCount,
            expiresAtEpochMillis = item.expiresAtEpochMillis,
            createdAtEpochSeconds = state?.createdAtEpochSeconds ?: 0L,
            isOld = state?.isOld ?: false
        )
    }

    fun toState(): ClassicCatalogItemState = ClassicCatalogItemState(createdAtEpochSeconds, isOld)
}

@Serializable
data class ClassicCatalogPreference(
    val boardKey: String,
    val sort: ClassicCatalogSort = ClassicCatalogSort.CATALOG,
    val layout: ClassicCatalogLayout = ClassicCatalogLayout.GRID,
    /** reference app's CatalogSortData.Default() enables both reply-priority flags. */
    val replyPriorityEnabled: Boolean = true,
    val showNonPriority: Boolean = true,
    val fewRepliesDelay: Int = 0
)

@Serializable
enum class ClassicNgKind {
    CATALOG_THREAD,
    CATALOG_WORD,
    /** The legacy CatalogExtract word: highlight/sort, but do not hide. */
    CATALOG_EXTRACT,
    /** The legacy CatalogIgnore word: hide matching catalog entries. */
    CATALOG_IGNORE,
    /** The legacy CatalogRefuse entry: hide one exact thread. */
    CATALOG_REFUSE,
    CATALOG_IMAGE,
    CATALOG_IMAGE_PHASH,
    THREAD_POST_NO,
    THREAD_POSTER_ID,
    THREAD_WORD,
    /** Body-only thread ignore rule from the legacy keyword database. */
    THREAD_IGNORE,
    /** Header-only thread refuse rule from the legacy keyword database. */
    THREAD_REFUSE,
    THREAD_IMAGE,
    THREAD_IMAGE_PHASH
}

@Serializable
data class ClassicNgRule(
    val id: String,
    val kind: ClassicNgKind,
    val scopeKey: String,
    val normalizedValue: String,
    val createdAtEpochMillis: Long,
    /** pHash rules store a 16-digit hexadecimal perceptual hash here. */
    val imageUrl: String? = null,
    /** Optional user-facing note used by the reference image-NG editor. */
    val memo: String = "",
    /**
     * reference app 18-20: the word is a regular expression, matched against the raw text
     * (full/half width and upper/lower case are told apart). Only word rules use it.
     */
    val isRegex: Boolean = false,
    /**
     * The hashes of the picture with its edges cut off a little (made as it was registered), so a copy posted trimmed is
     * found too. Empty for a rule made before, or when the picture could not be read for it: the whole hash alone.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val trimmedHashes: List<String> = emptyList()
)

/** The trimmed forms still told by the rule once its value is [value]: another picture's hash has none of this one's. */
fun ClassicNgRule.trimmedHashesFor(value: String): List<String> = if (value == normalizedValue) trimmedHashes else emptyList()

/** 3 depths × 7 ways of cutting, and the smoothed whole. */
const val MAX_COMPAT_NG_TRIMMED_HASHES = 22

const val MAX_COMPAT_NG_RULES = 10_000

const val MAX_COMPAT_NG_RULE_ID_CHARS = 300

const val MAX_COMPAT_NG_SCOPE_KEY_CHARS = 300

const val MAX_COMPAT_NG_VALUE_CHARS = 10_000

const val MAX_COMPAT_NG_IMAGE_URL_CHARS = 8_192

const val MAX_COMPAT_NG_MEMO_CHARS = 300

fun isValidCompatNgRule(rule: ClassicNgRule): Boolean =
    rule.id.length in 1..MAX_COMPAT_NG_RULE_ID_CHARS &&
        rule.scopeKey.length in 1..MAX_COMPAT_NG_SCOPE_KEY_CHARS &&
        rule.normalizedValue.length in 1..MAX_COMPAT_NG_VALUE_CHARS &&
        (rule.imageUrl?.length ?: 0) <= MAX_COMPAT_NG_IMAGE_URL_CHARS &&
        rule.memo.length <= MAX_COMPAT_NG_MEMO_CHARS &&
        rule.trimmedHashes.size <= MAX_COMPAT_NG_TRIMMED_HASHES && rule.trimmedHashes.all(::isValidCompatImagePhash)

fun requireValidCompatNgRule(rule: ClassicNgRule) {
    require(isValidCompatNgRule(rule)) { "Compatibility NG rule is invalid or too large" }
}

fun classicNgRuleId(kind: ClassicNgKind, scopeKey: String, normalizedValue: String, isRegex: Boolean = false): String =
    // A regular expression and a plain word with the same text are two rules (18-20's version key adds \u0001).
    "compat_ng_${kind.name.lowercase()}_${stableCompatHash("$scopeKey\u0000${if (isRegex) "\u0001" else ""}$normalizedValue")}"

fun isCompatNgScopeValid(
    kind: ClassicNgKind,
    scopeKey: String,
    boardKeys: Set<String>,
    tabKeys: Set<String>
): Boolean = when (kind) {
    ClassicNgKind.CATALOG_THREAD,
    ClassicNgKind.CATALOG_WORD,
    ClassicNgKind.CATALOG_EXTRACT,
    ClassicNgKind.CATALOG_IGNORE,
    ClassicNgKind.CATALOG_REFUSE,
    ClassicNgKind.CATALOG_IMAGE,
    ClassicNgKind.CATALOG_IMAGE_PHASH -> scopeKey == "*" || scopeKey in boardKeys

    ClassicNgKind.THREAD_IMAGE,
    ClassicNgKind.THREAD_IMAGE_PHASH -> scopeKey == "*" || scopeKey in boardKeys || scopeKey in tabKeys

    ClassicNgKind.THREAD_POST_NO -> scopeKey == "*" || scopeKey in tabKeys ||
        classicPostNgScopeBoardKey(scopeKey)?.let { it in boardKeys } == true

    ClassicNgKind.THREAD_POSTER_ID,
    ClassicNgKind.THREAD_WORD,
    ClassicNgKind.THREAD_IGNORE,
    ClassicNgKind.THREAD_REFUSE -> scopeKey == "*" || scopeKey in tabKeys
}

/** A post-only URL scope survives closing a tab without creating a tab in another mode's workspace. */
fun classicPostNgScopeBoardKey(scopeKey: String): String? = storeCanonicalThreadOf(scopeKey)
    ?.takeIf { it.canonicalUrl == scopeKey }
    ?.let { compatBoardKey(it.canonicalBoardUrl) }

/**
 * The thread scopes known to belong to [boardKey]: its tabs (open or closed) and history rows.
 * Deleting the board removes their NG with the board's own (L86).
 */
fun classicBoardThreadScopeKeys(
    boardKey: String,
    tabs: Iterable<ClassicTab>,
    history: Iterable<ClassicHistoryEntry>
): Set<String> = buildSet {
    tabs.forEach { tab -> if (tab.boardKey == boardKey) add(tab.key) }
    history.forEach { entry ->
        if (entry.boardKey == boardKey) runCatching { compatTabKey(entry.canonicalUrl) }.getOrNull()?.let(::add)
    }
}

/** [isScopedToRemovedBoard] for a stored row, whose kind may be one this version does not know (null). */
fun isCompatNgScopedToRemovedBoard(
    kind: ClassicNgKind?,
    scopeKey: String,
    boardKey: String,
    boardThreadKeys: Set<String> = emptySet()
): Boolean = scopeKey == boardKey || scopeKey in boardThreadKeys ||
    (kind == ClassicNgKind.THREAD_POST_NO && classicPostNgScopeBoardKey(scopeKey) == boardKey)

/**
 * 参考アプリ stores image NG's "この板のみ" scope as the board key. `tabKey` is
 * retained as a read-compatible fallback for rules written by earlier
 * Futacha builds which accidentally scoped the rule to one thread.
 */
fun ClassicNgRule.appliesToThreadImage(boardKey: String, tabKey: String): Boolean =
    scopeKey == "*" || scopeKey == boardKey || scopeKey == tabKey

fun classicThreadImageNgScopeKey(boardKey: String, localOnly: Boolean): String =
    if (localOnly) boardKey else "*"
