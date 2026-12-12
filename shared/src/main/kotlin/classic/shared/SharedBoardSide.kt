package com.valoser.futacha.shared.classic.shared



/** The store the boards are edited in while a mode is in use: the mode's own board list. */
enum class SharedBoardSide {
    /** ふたちゃ・ふたばー風・ふたったー風: the AppState board list. */
    APP_STATE,

    /** としあき(仮): the compatibility store. */
    COMPAT;

    companion object {
        fun of(usesAppStateData: Boolean): SharedBoardSide = if (usesAppStateData) APP_STATE else COMPAT
    }
}
