package com.valoser.futacha.shared.ai

/** The keys that name a board whatever the action: the board's id, name or address. */
internal val FUTACHA_AI_BOARD_KEYS = arrayOf("board", "boardId", "board_id", "boardName", "board_name", "boardUrl", "board_url")

/**
 * The actions about a board itself: open it, search the board list and open the result, delete it. Only for these does
 * a name, a query or a link name the board, and only these may match a board by part of its name.
 */
val FUTACHA_AI_BOARD_ACTIONS: Set<FutachaAiAction> =
    setOf(FutachaAiAction.OpenBoard, FutachaAiAction.SearchAndOpenBoard, FutachaAiAction.DeleteBoard)

/**
 * What a command says about its board, read by the role of its action. Any other action reads only the board keys and
 * matches them exactly: its "query" is a search word, its "name" an author, its "url" a thread, and taken for a board
 * they picked any board whose name held them (a search for "img" on another board, a watch word on the wrong board).
 */
sealed interface AiBoardSelector {
    val value: String

    /** Named by a board key: matched by id, name or address, exactly. */
    class Exact internal constructor(override val value: String) : AiBoardSelector

    /** A board action's selector (name, query or link included): may match part of a name. Made only by [boardSelector]. */
    class Loose private constructor(override val value: String) : AiBoardSelector {
        internal companion object {
            fun of(command: FutachaAiCommand): Loose? {
                if (command.action !in FUTACHA_AI_BOARD_ACTIONS) return null
                return command.parameter(*FUTACHA_AI_BOARD_KEYS, "name", "query", "q", "url", "link")?.let(::Loose)
            }
        }
    }
}

/** The board [this] names, by its action's role ([AiBoardSelector]); null when it names none. */
fun FutachaAiCommand.boardSelector(): AiBoardSelector? =
    if (action in FUTACHA_AI_BOARD_ACTIONS) AiBoardSelector.Loose.of(this)
    else parameter(*FUTACHA_AI_BOARD_KEYS)?.let { AiBoardSelector.Exact(it) }

/**
 * What a command says about its board: it names none ([None]), names a board in the list ([Named]), or names one no
 * board has ([Unknown]). The three are apart because "names none" and "names an unknown one" were both null, and a
 * caller's fallback to the board on screen then took a mistyped or removed board for the board on screen.
 * Every mode reads its board through [namedBoard] (AiCommandTargetArchitectureTest).
 */
sealed interface AiNamedBoard<out B : Any> {
    data object None : AiNamedBoard<Nothing>
    class Named<out B : Any> internal constructor(val board: B) : AiNamedBoard<B>
    class Unknown internal constructor(val name: String) : AiNamedBoard<Nothing>
}

/** The board this command names, found by [match] (which reads the selector by its role, [AiBoardSelector]). */
fun <B : Any> FutachaAiCommand.namedBoard(match: (AiBoardSelector) -> B?): AiNamedBoard<B> {
    val selector = boardSelector() ?: return AiNamedBoard.None
    return match(selector)?.let { AiNamedBoard.Named(it) } ?: AiNamedBoard.Unknown(selector.value)
}

/** The board a command is for: the one it names, else [shown] when it names none; null when it names one no board has. */
inline fun <B : Any> AiNamedBoard<B>.orShown(shown: () -> B?): B? = when (this) {
    AiNamedBoard.None -> shown()
    is AiNamedBoard.Named -> board
    is AiNamedBoard.Unknown -> null
}

fun FutachaAiCommand.searchQueryParameter(): String? {
    return parameter("query", "q", "word", "keyword", "search", "text", "value")
}

fun FutachaAiCommand.titleParameter(): String? {
    return parameter("title", "subject", "topic", "query", "q", "text")
}

fun FutachaAiCommand.wordParameter(): String? {
    return parameter("word", "query", "q", "keyword", "text", "value")
}

fun FutachaAiCommand.boardUrlParameter(): String? {
    return parameter("url", "boardUrl", "board_url", "link")
}

fun FutachaAiCommand.threadUrlParameter(): String? {
    return parameter("url", "threadUrl", "thread_url", "link")
}

fun FutachaAiCommand.threadIdParameter(): String? {
    return parameter("thread", "threadId", "thread_id", "threadNo", "thread_no", "postId", "post_id", "no", "res")
}

fun FutachaAiCommand.catalogModeParameter(): String? {
    return parameter("mode", "catalogMode", "catalog_mode", "sort", "order", "value")
}

fun FutachaAiCommand.draftNameParameter(): String? {
    return parameter("name", "author")
}

fun FutachaAiCommand.draftEmailParameter(): String? {
    return parameter("email", "mail", "mailAddress", "mail_address")
}

fun FutachaAiCommand.draftSubjectParameter(): String? {
    return parameter("subject", "title", "topic")
}

/** The body of a form an AI command drafts in: what the person typed stays, with [drafted] after it. */
internal fun draftCommentKeepingTyped(typed: String, drafted: String?): String = when {
    drafted == null || drafted == typed -> typed
    typed.isBlank() -> drafted
    else -> typed.trimEnd('\n') + "\n" + drafted
}

fun FutachaAiCommand.draftCommentParameter(): String? {
    return parameter("comment", "body", "text", "message", "content")
}

private val DRAFT_PASSWORD_PARAMETERS = arrayOf("password", "deleteKey", "delete_key", "deletePassword", "delete_password")

/** A web page may suggest draft content, but it cannot choose who can delete the eventual post. */
fun FutachaAiCommand.draftPasswordParameter(): String? =
    if (isFromExternalLink()) null else parameter(*DRAFT_PASSWORD_PARAMETERS)

internal fun FutachaAiCommand.ignoresExternalDraftPassword(): Boolean =
    isFromExternalLink() && (action == FutachaAiAction.DraftReply || action == FutachaAiAction.DraftThread) &&
        parameter(*DRAFT_PASSWORD_PARAMETERS) != null
