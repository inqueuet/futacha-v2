package com.valoser.futacha.shared.util

/** The class of the tag a site's hidden text (あいもげ's 隠し文字) is wrapped in inside a post body, one per line. */
const val POST_HIDDEN_TEXT_CLASS = "aimoge-spoiler"

/** What a run of hidden text becomes in text that leaves the screen (and what a screen reader says for it). */
const val POST_HIDDEN_TEXT_MARK = "（隠し文字）"

/**
 * Who reads a post body's text. Every place that turns a body into text says which (a structural test:
 * `PostBodyTextArchitectureTest`), so hidden text never leaves the screen by a conversion that forgot it.
 */
enum class PostTextUse {
    /**
     * A screen that covers hidden text itself (the decorated body), NG, search, extraction, quote matching: hidden text
     * is kept, so NG and search see the whole body and the screen covers the runs.
     */
    ON_SCREEN,

    /**
     * Text shown without the cover or sent away: a quote, a copy, a share, a caption, a memo, the watch, an AI. Each run
     * of hidden text becomes [POST_HIDDEN_TEXT_MARK].
     */
    LEAVES_THE_SCREEN,

    /** Read aloud: hidden text is left out. */
    SPOKEN,
}

private val hiddenRunRegex = Regex("<span class=\"$POST_HIDDEN_TEXT_CLASS\">[^<]*</span>")

/** The body [html] as [use] may read it; a body with no hidden text is returned as it is. */
fun postBodyHtmlFor(html: String, use: PostTextUse): String = when (use) {
    PostTextUse.ON_SCREEN -> html
    PostTextUse.LEAVES_THE_SCREEN, PostTextUse.SPOKEN ->
        if (!html.contains(POST_HIDDEN_TEXT_CLASS)) html
        else html.replace(hiddenRunRegex, if (use == PostTextUse.SPOKEN) "" else POST_HIDDEN_TEXT_MARK)
}
