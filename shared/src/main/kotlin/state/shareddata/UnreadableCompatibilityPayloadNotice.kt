package com.valoser.futacha.shared.state.shareddata



internal const val UNREADABLE_COMPATIBILITY_NOTICE_PATH = "compatibility/unreadable_compatibility_state.notice.txt"

internal const val UNREADABLE_COMPATIBILITY_NOTICE_KEY = "compatibility-payload"

internal const val UNREADABLE_COMPATIBILITY_NOTICE_TITLE = "としあき(仮)のデータを読み込めませんでした"

internal fun buildUnreadableCompatibilityPayloadNoticeMessage(
    backupFileName: String,
    location: String
): String = buildString {
    append("としあき(仮)モードの保存データ（タブ・履歴・NG・下書き・設定など）が破損していて読み取れなかったため、")
    append("空の状態で開始しました。")
    append("\n\n読み取れなかったデータは削除せず、")
    append(location)
    append("に「")
    append(backupFileName)
    append("」として残してあります。以後の保存で上書きされることはありません。")
}
