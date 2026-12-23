package com.valoser.futacha.shared.ui.ftutter

/** Unlike editing a draft, importing must never evict or shorten an existing one. */
internal data class FtutterDraftImport(
    val encoded: String,
    val added: Int,
    val rejected: Int,
    /** Drafts of the file for a thread it holds another draft of, with another text: the first one is taken. */
    val conflicting: Int,
) {
    val summary: String get() = "下書き ${added}件" + (if (rejected == 0) "" else
        "、下書き ${rejected}件は取り込みません（今の下書きと重複、または保存上限超過）") + if (conflicting == 0) "" else
        "、下書き ${conflicting}件は取り込みません（ファイルの中に同じ宛先の別の下書きがあります）"
    val notice: String? get() = listOfNotNull(
        if (rejected == 0) null else "下書き ${rejected}件は取り込みませんでした（今の下書きと重複、または保存上限超過）。今の下書きは残しました",
        if (conflicting == 0) null else "下書き ${conflicting}件は取り込みませんでした（ファイルの中に同じ宛先の別の下書きがあります）",
    ).takeIf { it.isNotEmpty() }?.joinToString("。")
}

/** Existing order and values win; a rejected large candidate does not prevent later small ones. */
internal fun ftutterMergeImportedDrafts(stored: String?, imported: Map<String, FtutterDraft>, conflicting: Int): FtutterDraftImport {
    val merged = LinkedHashMap(parseFtutterDrafts(stored))
    var added = 0
    var rejected = 0
    imported.forEach { (key, draft) ->
        if (draft.isEmpty) return@forEach
        val existing = merged[key]
        if (existing != null) {
            if (existing != draft) rejected++
            return@forEach
        }
        // A candidate past the import's bounds is left out whole (never cut), and the import says how many.
        if (!draft.fitsImportBounds() || merged.size >= FTUTTER_DRAFT_IMPORT_LIMIT) {
            rejected++
            return@forEach
        }
        val candidate = LinkedHashMap(merged).apply { put(key, draft) }
        if (encodeFtutterDraftsForStore(candidate).length > FTUTTER_DRAFT_STORE_MAX_CHARS) rejected++
        else { merged[key] = draft; added++ }
    }
    return FtutterDraftImport(encodeFtutterDraftsForStore(merged), added, rejected, conflicting)
}

/** The most drafts an import adds to, and the longest fields it takes; past them a candidate is left out whole. */
internal const val FTUTTER_DRAFT_IMPORT_LIMIT = 20
private const val FTUTTER_DRAFT_IMPORT_MAX_COMMENT_CHARS = 4_000
private const val FTUTTER_DRAFT_IMPORT_MAX_FIELD_CHARS = 200
private const val FTUTTER_DRAFT_IMPORT_MAX_PATH_CHARS = 4_096

private fun FtutterDraft.fitsImportBounds(): Boolean =
    listOf(title, name, mail).all { it.length <= FTUTTER_DRAFT_IMPORT_MAX_FIELD_CHARS } &&
        comment.length <= FTUTTER_DRAFT_IMPORT_MAX_COMMENT_CHARS &&
        sourceAttachmentPath.length <= FTUTTER_DRAFT_IMPORT_MAX_PATH_CHARS
