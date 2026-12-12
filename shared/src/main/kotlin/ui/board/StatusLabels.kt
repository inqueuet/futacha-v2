package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.model.ThreadStatus

internal fun ClassicTab.confirmedStatus(): ThreadStatus =
    ThreadStatus(isDead, isIsolated, isDeleted, isExploded)

internal fun threadStatusText(status: ThreadStatus?): String = buildList {
    if (status?.isIsolated == true) add("隔離")
    if (status?.isAdminDeleted == true) add("管理者削除")
    else if (status?.isDeleted == true) add("削除")
    if (status?.isDead == true) add("落ち")
}.joinToString("・")

/** Compact thumbnail tabs have a fixed slot; the list and accessibility retain every confirmed flag. */
internal fun threadStatusBadgeText(status: ThreadStatus?): String = when {
    status?.isAdminDeleted == true -> "管削"
    status?.isDeleted == true -> "削除"
    status?.isIsolated == true -> "隔離"
    status?.isDead == true -> "落ち"
    else -> ""
}
