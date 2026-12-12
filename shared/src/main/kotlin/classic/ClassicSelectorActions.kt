package com.valoser.futacha.shared.classic

internal enum class ClassicSelectorActionEffect {
    NONE,
    CHECK_UPDATES,
    RELOAD_CURRENT,
    SELECT_TAB,
    REPLY_CURRENT,
    CLOSE_TAB,
    OPEN_MENU
}

internal fun resolveCompatSelectorLongTapEffect(
    configuredAction: String,
    threadContext: Boolean,
    isCurrentTab: Boolean
): ClassicSelectorActionEffect = when (configuredAction) {
    "何もしない" -> ClassicSelectorActionEffect.NONE
    "更新の確認" -> ClassicSelectorActionEffect.CHECK_UPDATES
    "再読み込み" -> if (threadContext && isCurrentTab) {
        ClassicSelectorActionEffect.RELOAD_CURRENT
    } else {
        ClassicSelectorActionEffect.SELECT_TAB
    }
    "レスを書き込む" -> if (threadContext && isCurrentTab) {
        ClassicSelectorActionEffect.REPLY_CURRENT
    } else {
        ClassicSelectorActionEffect.SELECT_TAB
    }
    "スレを閉じる" -> ClassicSelectorActionEffect.CLOSE_TAB
    else -> ClassicSelectorActionEffect.OPEN_MENU
}

internal fun resolveCompatSelectorMenuEffect(choice: String): ClassicSelectorActionEffect = when (choice) {
    "更新の確認" -> ClassicSelectorActionEffect.CHECK_UPDATES
    "再読み込み" -> ClassicSelectorActionEffect.RELOAD_CURRENT
    "レスを書き込む" -> ClassicSelectorActionEffect.REPLY_CURRENT
    "スレを閉じる" -> ClassicSelectorActionEffect.CLOSE_TAB
    else -> ClassicSelectorActionEffect.NONE
}

internal fun classicSelectorContextChoices(
    threadContext: Boolean,
    isCurrentTab: Boolean
): List<String> = buildList {
    add("更新の確認")
    if (threadContext && isCurrentTab) {
        add("再読み込み")
        add("レスを書き込む")
    }
    add("スレを閉じる")
}
