package com.valoser.futacha.shared.classic.ftutter

/** スレッドURLから番号を取る（`…/res/123.htm`）。 */
internal fun ftutterThreadIdFromUrl(url: String): String? =
    FTUTTER_RES_NUMBER.find(url)?.groupValues?.get(1)
        ?: com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl(url)
            ?.takeIf { it.site == com.valoser.futacha.shared.site.BoardSite.AIMOGE }?.threadId

// Built once, not for each call (A21).
internal val FTUTTER_RES_NUMBER = Regex("/res/([0-9]+)\\.htm")
