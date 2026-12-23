package com.valoser.futacha.shared.state

/** Told when a setting the person chose could not be stored: the old value stays. */
const val SETTING_NOT_SAVED_NOTICE: String = "設定を保存できませんでした"

/** For a caller whose failures are caught and told in one place: a setting's save that answers false is one of them. */
fun Boolean.orSettingNotSaved() {
    check(this) { "端末に書き込めませんでした" }
}
